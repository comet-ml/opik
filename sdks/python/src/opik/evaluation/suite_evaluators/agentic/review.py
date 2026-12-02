"""Trace review: the agent checks a run itself and reports its findings as assertions.

Instead of writing criteria up front and judging them, the reviewer reads the
trace with the same tools the agentic judge uses. It checks the claims and
steps it finds and returns each one as an assertion with a verdict. Findings
go to the same assertion table as user-defined assertions, labelled as
generated.
"""

import json
import logging
from typing import Any, List, Optional

import pydantic

from opik.evaluation.metrics import base_metric, score_result
from opik.evaluation.models import models_factory
from opik.evaluation.suite_evaluators.llm_judge import config as llm_judge_config
from opik.evaluation.suite_evaluators.llm_judge import strategy_selector

from . import judge as agentic_judge
from . import loop
from .compression import span_tree_serializer

LOGGER = logging.getLogger(__name__)

REVIEW_NAME = "trace_review"
GENERATED_SOURCE = "generated"
SUITE_ASSERTION_CATEGORY = "suite_assertion"
DEFAULT_MAX_FINDINGS = 5


class ReviewFinding(pydantic.BaseModel):
    """One checkable statement about the run, and whether the trace supports it."""

    assertion: str
    passed: bool
    reason: str
    confidence: float = pydantic.Field(ge=0.0, le=1.0)


class ReviewFindings(pydantic.BaseModel):
    """Structured output the reviewer submits."""

    findings: List[ReviewFinding]


REVIEW_SYSTEM_PROMPT = """You review the trace of an AI agent's run and check it yourself.

You have the run's input, a flat overview of every span (tool calls, model calls, and their inputs and outputs), and tools to read, scan, or search any span in full.

Go through the run and check what it claims and what it does:
- The claims in its final output and in its intermediate messages. Check each one against the trace.
- The steps it took. Check that any data it relied on actually came back from a tool or a retrieval, and that the steps it reports match what the spans show.
- Problems you notice, such as failed or ignored tool results, errors, or contradictions.

Each finding is one short, checkable statement about this run, written as an assertion, with passed set to whether the trace supports it.

Rules for evidence:
- Evidence is content from other spans: tool results, retrieved data, and the input. The final output is not evidence for claims it makes itself.
- A claim with no support in the trace fails. Missing evidence is a failure, not a pass.
- A truncation marker is not evidence of absence. Use the tools to read the hidden content before deciding.
- Do not write findings about style unless the input asks for it.
- Do not offer to check something later. Check it now, or leave it out.
- Write reasons in English and cite the span that supports or contradicts the finding."""

REVIEW_USER_TEMPLATE = """## Input
---BEGIN INPUT---
{input}
---END INPUT---

## Trace overview
---BEGIN OVERVIEW---
{overview}
---END OVERVIEW---

## Already checked elsewhere (do not repeat)
{existing}

Report between 1 and {max_findings} findings. When every finding is decided, submit them with submit_verdict."""

REVIEW_WRAPUP_INSTRUCTION = (
    "Based on what you have observed via the tools, return the final JSON object "
    "with your findings now. Do not call any more tools."
)

REVIEW_VERDICT_DESCRIPTION = (
    "Submit the findings for this run. Call this once every finding is decided; "
    "it ends the review."
)


def _format_input(value: Any) -> str:
    if isinstance(value, str):
        return value
    return json.dumps(value, indent=2, default=str)


def _failed(reason: str) -> score_result.ScoreResult:
    return score_result.ScoreResult(
        name=REVIEW_NAME,
        value=0.0,
        reason=reason,
        scoring_failed=True,
    )


class TraceReviewJudge(base_metric.BaseMetric):
    """Metric in which the agent reviews the trace and reports findings as assertions.

    Scored like any other suite metric, with ``input`` and the trace context
    supplied by the engine. Each finding becomes one assertion result.

    Args:
        max_findings: Upper bound on findings per item.
        existing_assertions: Assertions already defined for the suite. The
            reviewer is told not to repeat them.
        model: Model used for the review. Defaults to the LLMJudge default model.
        track: Whether to track the review calls.
        project_name: Optional project name for tracking.
    """

    def __init__(
        self,
        *,
        max_findings: int = DEFAULT_MAX_FINDINGS,
        existing_assertions: Optional[List[str]] = None,
        model: Optional[str] = None,
        track: bool = True,
        project_name: Optional[str] = None,
        max_rounds: int = loop.SUITE_MAX_TOOL_CALL_ROUNDS,
    ) -> None:
        super().__init__(name=REVIEW_NAME, track=track, project_name=project_name)
        if max_findings < 1:
            raise ValueError("max_findings must be at least 1")
        if max_rounds < 1:
            raise ValueError("max_rounds must be at least 1")
        self._max_findings = max_findings
        self._max_rounds = max_rounds
        self._existing_assertions = list(existing_assertions or [])
        self._model_name = model or llm_judge_config.DEFAULT_MODEL_NAME
        self._model = models_factory.get(model_name=self._model_name, track=track)
        self._registry = agentic_judge.default_tool_registry()

    def score(
        self,
        input: Any,
        output: Any,
        **kwargs: Any,
    ) -> List[score_result.ScoreResult]:
        ctx = kwargs.get("trace_tool_context")
        if ctx is None:
            return [_failed("Trace review needs a trace context; none was available.")]

        try:
            return self._review(input, ctx)
        except (pydantic.ValidationError, ValueError) as exc:
            LOGGER.warning("Trace review failed: %s", exc)
            return [_failed(f"Trace review failed: {exc}")]

    def _review(self, input: Any, ctx: Any) -> List[score_result.ScoreResult]:
        sized = span_tree_serializer.pick_overview_io_char_limit(
            trace=ctx.trace,
            spans=ctx.spans,
            parent_by_child=ctx.parent_by_child,
            budget_tokens=strategy_selector.compute_budget_tokens(self._model_name),
        )
        existing = "\n".join(f"- {a}" for a in self._existing_assertions) or "(none)"
        user_prompt = REVIEW_USER_TEMPLATE.format(
            input=_format_input(input),
            overview=json.dumps(sized.overview, indent=2, default=str),
            existing=existing,
            max_findings=self._max_findings,
        )
        content = loop.run_agentic_judge(
            model=self._model,
            system_prompt=REVIEW_SYSTEM_PROMPT,
            user_prompt=user_prompt,
            wrapup_instruction=REVIEW_WRAPUP_INSTRUCTION,
            registry=self._registry,
            ctx=ctx,
            response_format=ReviewFindings,
            overview_truncated=sized.has_truncations,
            verdict_description=REVIEW_VERDICT_DESCRIPTION,
            max_rounds=self._max_rounds,
        )
        if not content:
            raise ValueError("reviewer returned an empty response")
        parsed = ReviewFindings.model_validate_json(content)

        existing_set = set(self._existing_assertions)
        seen: set = set()
        results: List[score_result.ScoreResult] = []
        for finding in parsed.findings:
            text = finding.assertion.strip()
            if not text or text in existing_set or text in seen:
                continue
            seen.add(text)
            results.append(
                score_result.ScoreResult(
                    name=text,
                    value=finding.passed,
                    reason=finding.reason,
                    category_name=SUITE_ASSERTION_CATEGORY,
                    metadata={
                        "confidence": finding.confidence,
                        "source": GENERATED_SOURCE,
                    },
                )
            )
        return results[: self._max_findings]
