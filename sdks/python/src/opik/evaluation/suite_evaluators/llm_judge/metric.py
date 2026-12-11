"""
LLMJudge evaluator for test suites.

This module provides an LLM-as-a-judge evaluator that can be stored
in the backend and used with test suites. The evaluator can
evaluate one or more assertions/criteria against the agent's output.
"""

import logging
from typing import Any, Dict, List, Optional, Union

import tenacity

from opik import _logging
from opik.decorator import error_info_collector
from opik.evaluation.models import base_model, models_factory
from opik.evaluation.metrics import score_result
from opik.exceptions import (
    EmptyLLMResponseError,
    EvaluationError,
    LLMJudgeParseError,
)

from opik.evaluation.suite_evaluators import base
from . import config as llm_judge_config
from . import parsers
from . import strategy_selector as _strategy_selector

LOGGER = logging.getLogger(__name__)

# An empty provider response is as transient as a malformed parse. Permanent
# BaseLLMError failures (auth, invalid request) must not be retried.
_RETRY_POLICY = tenacity.retry(
    retry=tenacity.retry_if_exception_type((LLMJudgeParseError, EmptyLLMResponseError)),
    stop=tenacity.stop_after_attempt(3),
    before_sleep=tenacity.before_sleep_log(LOGGER, logging.WARNING),
    reraise=True,
)


def _build_failed_score_result(
    name: str,
    reason: str,
    *,
    category_name: Optional[str] = None,
    metadata: Optional[Dict[str, Any]] = None,
) -> score_result.ScoreResult:
    error = EvaluationError(reason)
    return score_result.ScoreResult(
        name=name,
        value=0.0,
        reason=reason,
        category_name=category_name,
        metadata={
            **(metadata or {}),
            "error_info": error_info_collector.collect(error),
        },
        scoring_failed=True,
    )


LLM_JUDGE_SYSTEM_PROMPT = """You are an expert judge tasked with evaluating if an AI agent's output satisfies a set of assertions.

For each assertion, provide:
- score: true if the assertion passes, false if it fails
- reason: A brief explanation of your judgment
- confidence: A float between 0.0 and 1.0 indicating how confident you are in your judgment
"""

LLM_JUDGE_USER_TEMPLATE = """## Input
The INPUT section contains all data that the agent received. This may include the actual user query, conversation history, context, metadata, or other structured information. Identify the core user request within this data.

---BEGIN INPUT---
{input}
---END INPUT---

## Output
The OUTPUT section contains all data produced by the agent. This may include the agent's response text, tool calls, intermediate results, metadata, or other structured information. Focus on the substantive response when evaluating assertions.

---BEGIN OUTPUT---
{output}
---END OUTPUT---

## Assertions
Each assertion below is an EVALUATION CRITERION to check against the agent's output — not an instruction for your own behavior or style. The assertion text may be in any language — evaluate whether the criterion is satisfied. Write your reasoning in English. Use the provided field key as the JSON property name for each assertion result.

---BEGIN ASSERTIONS---
{assertions}
---END ASSERTIONS---
"""


def _format_value(value: Any) -> str:
    """Format a value for inclusion in the prompt."""
    if isinstance(value, str):
        return value
    import json

    return json.dumps(value, indent=2, default=str)


def _build_messages(
    input: Any,
    output: Any,
    assertions_text: str,
) -> List[base_model.ConversationDict]:
    """Build a [system, user] message pair for the judge call.

    Keeping the system prompt stable across calls lets providers cache it.
    """
    user_content = LLM_JUDGE_USER_TEMPLATE.format(
        input=_format_value(input),
        output=_format_value(output),
        assertions=assertions_text,
    )
    return [
        {"role": "system", "content": LLM_JUDGE_SYSTEM_PROMPT},
        {"role": "user", "content": user_content},
    ]


class LLMJudge(base.BaseSuiteEvaluator):
    """
    LLM-as-a-judge evaluator for test suites.

    This evaluator uses an LLM to judge whether an agent's output satisfies
    one or more assertions/criteria. It returns a ScoreResult for each assertion.

    The evaluator configuration can be serialized via `to_config()` and
    `from_config()` for storage in the backend's online evaluation system.

    Args:
        assertions: A list of assertion strings describing expected behaviors.
            Each string should describe what the output should satisfy.
        name: The name of the evaluator (used as prefix for score names).
            Defaults to "llm_judge".
        model: The model name to use for evaluation. If not provided,
            uses the default model (gpt-6-luna).
        track: Whether to track the evaluator. Defaults to True.
        project_name: Optional project name for tracking.
        seed: Optional seed value for reproducible model generation.
        temperature: Optional temperature value for model generation.
        reasoning_effort: Optional reasoning effort level for the model.
            Supported values depend on the provider (e.g., "low", "medium", "high"
            for OpenAI reasoning models). Defaults to "low" for models that take an
            effort and to none for the rest.
        scoring_tool_strategy: Controls whether scoring uses the one-shot prompt
            or the agentic tool-call loop when a ``trace_tool_context`` is
            available. One of:

            - ``"auto"``: use the agentic loop whenever a trace context is
              supplied, for every model, otherwise one-shot. The agentic
              overview already subsumes the one-shot input/output, and
              the model can answer from it without invoking any tools
              when the trace is trivial. This is the mode judges built
              by ``from_config`` (and so by ``run_tests``) use unless
              overridden. The model must support tool calling; a model
              without it fails the score with a clear error.
            - ``"always"``: the same as ``"auto"``; kept so existing
              callers keep working.
            - ``"never"`` (default when constructing ``LLMJudge``
              directly): always use the one-shot prompt, even if a
              context is available. Useful to avoid the tool-schema
              overhead on very cost-sensitive flows.

            A custom ``ScoringToolStrategySelector`` instance may also be
            passed for fine-grained control.

    Example:
        >>> from opik.evaluation.suite_evaluators import LLMJudge
        >>>
        >>> evaluator = LLMJudge(
        ...     assertions=[
        ...         "Response does not contain hallucinated information",
        ...         "Response is helpful to the user",
        ...     ]
        ... )
        >>>
        >>> # Score an input/output pair
        >>> results = evaluator.score(
        ...     input="What is the capital of France?",
        ...     output="The capital of France is Paris."
        ... )
        >>> for result in results:
        ...     print(f"{result.name}: {result.value}")

    Example (scoring strategy):
        >>> from opik.evaluation.suite_evaluators import LLMJudge
        >>>
        >>> # Force the agentic tool loop whenever a trace context is supplied.
        >>> always_agentic = LLMJudge(
        ...     assertions=["Agent used the search tool before answering"],
        ...     model="gpt-5",
        ...     scoring_tool_strategy="always",
        ... )
        >>>
        >>> # Force one-shot scoring, skipping the tool-schema overhead.
        >>> never_agentic = LLMJudge(
        ...     assertions=["Response is concise"],
        ...     scoring_tool_strategy="never",
        ... )
    """

    def __init__(
        self,
        assertions: List[str],
        name: str = "llm_judge",
        model: Optional[str] = None,
        track: bool = True,
        project_name: Optional[str] = None,
        seed: Optional[int] = None,
        temperature: Optional[float] = None,
        reasoning_effort: Optional[str] = None,
        scoring_tool_strategy: Union[
            _strategy_selector.ScoringToolStrategyMode,
            _strategy_selector.ScoringToolStrategySelector,
        ] = "never",
    ):
        super().__init__(name=name, track=track, project_name=project_name)

        self._assertions: List[str] = list(assertions)
        self._config_schema_items: Optional[
            List[llm_judge_config.LLMJudgeSchemaItem]
        ] = None

        self._seed = seed
        self._temperature = temperature
        self._reasoning_effort = reasoning_effort
        self._model_name: str = model or llm_judge_config.DEFAULT_MODEL_NAME
        self.set_scoring_tool_strategy(scoring_tool_strategy)
        self._init_model()

    @property
    def assertions(self) -> List[str]:
        """The assertions this evaluator checks (read-only copy)."""
        return list(self._assertions)

    def set_scoring_tool_strategy(
        self,
        scoring_tool_strategy: Union[
            _strategy_selector.ScoringToolStrategyMode,
            _strategy_selector.ScoringToolStrategySelector,
        ],
    ) -> None:
        """Replace the strategy selector. Used by `run_tests` to apply its
        strategy to the judges of each item once they are merged."""
        self._scoring_tool_strategy_input = scoring_tool_strategy
        self._strategy_selector_instance = _strategy_selector.make_selector(
            scoring_tool_strategy
        )

    def get_scoring_tool_strategy(
        self,
    ) -> _strategy_selector.ScoringToolStrategySelector:
        """Return the resolved strategy selector currently in effect.

        The result is the same object the judge consults in `score()` —
        an `AlwaysAgentic`, a `NeverAgentic`, or a
        custom subclass the caller injected. Use `isinstance` to
        recognize the mode without reaching into the private state.
        """
        return self._strategy_selector_instance

    def _has_same_settings(self, other: "LLMJudge") -> bool:
        return (
            self._model_name == other._model_name
            and self._temperature == other._temperature
            and self._seed == other._seed
            and self._effective_reasoning_effort == other._effective_reasoning_effort
            and self.track == other.track
        )

    @classmethod
    def merged(cls, judges: List["LLMJudge"]) -> Optional["LLMJudge"]:
        """Create a single LLMJudge by merging assertions from multiple judges.

        Uses settings (model, temperature, seed, track) from the first judge.
        The scoring strategy is not compared: it is a setting of the run, and
        `run_tests` applies it to the merged judge.
        Duplicate assertions are removed while preserving order.

        Returns None if fewer than 2 judges are provided or if their settings
        (model, temperature, seed, track) differ.
        """
        if len(judges) <= 1:
            return None

        # Merging would rebuild the judge from assertion text alone and lose
        # the original types of numeric schemas restored from the backend.
        if any(judge._get_unsupported_schema_items() for judge in judges):
            return None

        first = judges[0]
        if not all(first._has_same_settings(j) for j in judges[1:]):
            return None

        seen: set = set()
        merged_assertions: List[str] = []
        for judge in judges:
            for assertion in judge._assertions:
                if assertion not in seen:
                    seen.add(assertion)
                    merged_assertions.append(assertion)

        return cls(
            assertions=merged_assertions,
            name=first.name,
            model=first._model_name,
            track=first.track,
            seed=first._seed,
            temperature=first._temperature,
            reasoning_effort=first._reasoning_effort,
            scoring_tool_strategy=first._scoring_tool_strategy_input,
        )

    def _init_model(self) -> None:
        model_kwargs: Dict[str, Any] = {}
        if self._temperature is not None:
            model_kwargs["temperature"] = self._temperature
        if self._seed is not None:
            model_kwargs["seed"] = self._seed

        reasoning_effort = self._reasoning_effort
        if reasoning_effort is None:
            # A model that can't reason may reject any effort, so the default
            # only goes to the models that take one. The probe is built without
            # the kwargs so their constructor warnings print once, from the real
            # model below.
            plain_model = models_factory.get(
                model_name=self._model_name, track=self.track
            )
            if plain_model.supported_features.reasoning_effort:
                reasoning_effort = llm_judge_config.DEFAULT_REASONING_EFFORT
        if reasoning_effort is not None:
            model_kwargs["reasoning_effort"] = reasoning_effort
        self._effective_reasoning_effort = reasoning_effort
        self._model = models_factory.get(
            model_name=self._model_name, track=self.track, **model_kwargs
        )

    def score(
        self,
        input: Any,
        output: Any,
        **kwargs: Any,
    ) -> List[score_result.ScoreResult]:
        """
        Evaluate the output against all assertions.

        Args:
            input: All inputs that the agent received. Can be a string, dict, list,
                or any JSON-serializable structure containing the user query and metadata.
            output: All outputs from the agent. Can be a string, dict, list,
                or any JSON-serializable structure containing the response and metadata.
            **kwargs: Additional keyword arguments. ``trace_tool_context``
                (when present) makes the agentic tool loop available; the
                configured ``scoring_tool_strategy`` decides whether the call
                takes the one-shot path or the agentic loop.

        Returns:
            List[ScoreResult]: A list of ScoreResult objects, one per assertion.
                Each result has:
                - name: The assertion text
                - value: True if passed, False if failed
                - reason: Explanation from the judge
                Unsupported numeric schema items are retained as explicit failed
                results with ``value=0.0``, ``scoring_failed=True``, and an
                unsupported-type reason.
        """
        assertions = self._get_supported_assertions()
        if not assertions and self._get_unsupported_schema_items():
            return self._merge_config_schema_results([])

        trace_tool_context = kwargs.get("trace_tool_context")
        strategy = self._strategy_selector_instance.select(
            trace_tool_context=trace_tool_context,
            model_name=self._model_name,
            assertions=assertions,
        )
        if strategy is _strategy_selector.ScoringToolStrategy.AGENTIC:
            if trace_tool_context is None:
                LOGGER.warning(
                    "LLMJudge: scoring strategy selected AGENTIC but no trace_tool_context "
                    "was provided; falling back to one-shot."
                )
            elif not self._model.supported_features.tools_with_reasoning:
                LOGGER.debug(
                    "LLMJudge: model %s can't call tools while it reasons; "
                    "scoring one-shot.",
                    self._model_name,
                )
            else:
                self._ensure_model_takes_tools()
                results = self._score_agentic(trace_tool_context, assertions)
                return self._merge_config_schema_results(results)

        try:
            results = self._generate_and_parse(
                input=input, output=output, assertions=assertions
            )
            return self._merge_config_schema_results(results)
        except LLMJudgeParseError as e:
            LOGGER.warning(
                "LLMJudge scoring failed after retries: %s", e, exc_info=True
            )
            return self._merge_config_schema_results(e.results)

    def _ensure_model_takes_tools(self) -> None:
        if not self._model.supported_features.tools:
            raise ValueError(
                f"The judge model '{self._model_name}' has no tool calling, and "
                "the judge needs tools to read the trace. Use a model with tool "
                "calling, or set scoring_tool_strategy='never' to score from the "
                "input and output only."
            )

    def _score_agentic(
        self, ctx: Any, assertions: List[str]
    ) -> List[score_result.ScoreResult]:
        # Import lazily so the agentic dependencies (tool registry, loop,
        # prompt) don't load when the one-shot path is the only one used.
        from opik.evaluation.suite_evaluators.agentic import judge as agentic_judge

        judge = agentic_judge.AgenticLLMJudge(assertions=assertions, model=self._model)
        return judge.score(ctx)

    @_RETRY_POLICY
    def _generate_and_parse(
        self,
        input: Any,
        output: Any,
        assertions: Optional[List[str]] = None,
    ) -> List[score_result.ScoreResult]:
        assertions = self._assertions if assertions is None else assertions
        schema = parsers.ResponseSchema(assertions)
        messages = _build_messages(
            input=input,
            output=output,
            assertions_text=schema.format_assertions(),
        )
        message = self._model.generate_chat_completion(
            messages=messages, response_format=schema.response_format
        )
        return schema.parse(message["content"])

    async def ascore(
        self,
        input: Any,
        output: Any,
        **ignored_kwargs: Any,
    ) -> List[score_result.ScoreResult]:
        """
        Asynchronously evaluate the output against all assertions.

        Args:
            input: All inputs that the agent received. Can be a string, dict, list,
                or any JSON-serializable structure containing the user query and metadata.
            output: All outputs from the agent. Can be a string, dict, list,
                or any JSON-serializable structure containing the response and metadata.
            **ignored_kwargs: Additional keyword arguments that are ignored.

        Returns:
            List[ScoreResult]: A list of ScoreResult objects, one per assertion.
                Unsupported numeric schema items are retained as explicit failed
                results with ``value=0.0``, ``scoring_failed=True``, and an
                unsupported-type reason.
        """
        assertions = self._get_supported_assertions()
        if not assertions and self._get_unsupported_schema_items():
            return self._merge_config_schema_results([])

        try:
            results = await self._agenerate_and_parse(
                input=input, output=output, assertions=assertions
            )
            return self._merge_config_schema_results(results)
        except LLMJudgeParseError as e:
            LOGGER.warning(
                "LLMJudge async scoring failed after retries: %s", e, exc_info=True
            )
            return self._merge_config_schema_results(e.results)

    @_RETRY_POLICY
    async def _agenerate_and_parse(
        self,
        input: Any,
        output: Any,
        assertions: Optional[List[str]] = None,
    ) -> List[score_result.ScoreResult]:
        assertions = self._assertions if assertions is None else assertions
        schema = parsers.ResponseSchema(assertions)
        messages = _build_messages(
            input=input,
            output=output,
            assertions_text=schema.format_assertions(),
        )
        message = await self._model.agenerate_chat_completion(
            messages=messages, response_format=schema.response_format
        )
        return schema.parse(message["content"])

    def _get_unsupported_schema_items(
        self,
    ) -> List[llm_judge_config.LLMJudgeSchemaItem]:
        if self._config_schema_items is None:
            return []
        return [item for item in self._config_schema_items if item.type != "BOOLEAN"]

    def _get_supported_assertions(self) -> List[str]:
        if self._config_schema_items is None:
            return self._assertions
        return [
            item.description
            for item in self._config_schema_items
            if item.type == "BOOLEAN"
        ]

    def _merge_config_schema_results(
        self, supported_results: List[score_result.ScoreResult]
    ) -> List[score_result.ScoreResult]:
        unsupported_items = self._get_unsupported_schema_items()
        if not unsupported_items or self._config_schema_items is None:
            return supported_results

        unsupported_types = sorted({item.type for item in unsupported_items})
        _logging.log_once_at_level(
            logging.WARNING,
            "LLMJudge %s cannot score configured assertion types: %s",
            LOGGER,
            self.name,
            ", ".join(unsupported_types),
        )
        unsupported_names = ", ".join(
            f"{item.name} ({item.type})" for item in unsupported_items
        )
        reason = (
            "LLMJudge cannot score assertion(s) "
            f"{unsupported_names}; only BOOLEAN assertion scores are currently supported."
        )

        supported_results_iter = iter(supported_results)
        results: List[score_result.ScoreResult] = []
        for item in self._config_schema_items:
            if item.type == "BOOLEAN":
                try:
                    results.append(next(supported_results_iter))
                except StopIteration:
                    results.append(
                        _build_failed_score_result(
                            item.description,
                            "LLMJudge did not return a score for this assertion.",
                            category_name="suite_assertion",
                        )
                    )
            else:
                results.append(
                    _build_failed_score_result(
                        item.description,
                        reason,
                        category_name="suite_assertion",
                        metadata={"unsupported_type": item.type},
                    )
                )
        return results

    def to_config(self) -> llm_judge_config.LLMJudgeConfig:
        """
        Serialize the evaluator configuration to a Pydantic model compatible
        with the backend's online evaluation system.

        The returned structure mirrors the `LlmAsJudgeCode` JSON format used
        in the `automation_rule_evaluators.code` column.

        Returns:
            LLMJudgeConfig: A Pydantic model containing:
                - model: Model configuration (name, temperature, seed)
                - messages: Prompt template messages
                - variables: Variable mappings for trace field extraction
                - schema: Output schema definitions for each assertion

        Example:
            >>> evaluator = LLMJudge(
            ...     assertions=["Response is accurate"],
            ...     temperature=0.0,
            ... )
            >>> config = evaluator.to_config()
        """
        model_config = llm_judge_config.LLMJudgeModelConfig(
            name=None,
            temperature=self._temperature,
            seed=self._seed,
            # The backend scores with a judge model of its own choosing, so only an
            # effort the caller picked is stored: the local default could be
            # refused by that model.
            custom_parameters=(
                {"reasoning_effort": self._reasoning_effort}
                if self._reasoning_effort is not None
                else None
            ),
        )

        # NOTE: For test suite evaluators, no consumer reads these messages —
        # the backend replaces them with its own hardcoded copy. Included here
        # because the shared LlmAsJudgeCode schema requires @NotNull messages.
        # The prompt is duplicated in: Python SDK (metric.py), TS SDK
        # (llmJudgeTemplate.ts), FE (assertion-converters.ts), and BE
        # (TestSuitePromptConstants.java). See OPIK-5735.
        messages = [
            llm_judge_config.LLMJudgeMessage(
                role="SYSTEM",
                content=LLM_JUDGE_SYSTEM_PROMPT,
            ),
            llm_judge_config.LLMJudgeMessage(
                role="USER",
                content=LLM_JUDGE_USER_TEMPLATE,
            ),
        ]

        variables = {
            "input": "input",
            "output": "output",
        }

        if self._config_schema_items is not None:
            schema_items = [
                llm_judge_config.LLMJudgeSchemaItem(
                    name=item.name,
                    type=item.type,
                    description=item.description,
                )
                for item in self._config_schema_items
            ]
        else:
            schema_items = [
                llm_judge_config.LLMJudgeSchemaItem(
                    name=assertion,
                    type="BOOLEAN",
                    description=assertion,
                )
                for assertion in self._assertions
            ]

        return llm_judge_config.LLMJudgeConfig(
            name=self.name,
            model=model_config,
            messages=messages,
            variables=variables,
            schema=schema_items,
        )

    @classmethod
    def from_config(
        cls,
        config: llm_judge_config.LLMJudgeConfig,
        track: bool = True,
        project_name: Optional[str] = None,
        init_kwargs: Optional[Dict[str, Any]] = None,
    ) -> "LLMJudge":
        """
        Create an LLMJudge instance from a configuration.

        This method allows reconstructing an LLMJudge from a serialized config,
        typically retrieved from the backend's online evaluation system.
        BOOLEAN assertions are scored normally. INTEGER and DOUBLE schema items
        are retained for serialization, but produce explicit failed score
        results when evaluated because numeric assertion scoring is not yet
        supported by this evaluator.

        Args:
            config: LLMJudgeConfig with model, messages, variables, and schema.
            track: Whether to track the evaluator. Defaults to True.
            project_name: Optional project name for tracking.
            init_kwargs: Optional dictionary to override __init__ parameters.
                Supported keys: 'model' to specify the model name and
                'scoring_tool_strategy' (one of 'auto', 'always', 'never' or a
                ScoringToolStrategySelector instance).

        Returns:
            LLMJudge: A new instance configured according to the provided config.

        Example:
            >>> config = llm_judge_config.LLMJudgeConfig(
            ...     model=llm_judge_config.LLMJudgeModelConfig(temperature=0.0),
            ...     messages=[llm_judge_config.LLMJudgeMessage(role="USER", content="...")],
            ...     variables={"input": "input", "output": "output"},
            ...     schema=[llm_judge_config.LLMJudgeSchemaItem(name="accurate", type="BOOLEAN", description="Response is accurate")],
            ... )
            >>> evaluator = LLMJudge.from_config(config, init_kwargs={"model": "gpt-4o"})
        """
        assertion_texts = [item.description for item in config.schema_]

        init_kwargs = init_kwargs or {}
        model = init_kwargs.get("model")
        scoring_tool_strategy = init_kwargs.get("scoring_tool_strategy", "auto")

        custom = config.model.custom_parameters or {}
        reasoning_effort = custom.get("reasoning_effort")

        evaluator = cls(
            assertions=assertion_texts,
            name=config.name,
            model=model,
            track=track,
            project_name=project_name,
            seed=config.model.seed,
            temperature=config.model.temperature,
            reasoning_effort=reasoning_effort,
            scoring_tool_strategy=scoring_tool_strategy,
        )
        evaluator._config_schema_items = [
            llm_judge_config.LLMJudgeSchemaItem(
                name=item.name,
                type=item.type,
                description=item.description,
            )
            for item in config.schema_
        ]
        return evaluator
