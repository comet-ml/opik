"""Tool-call loop driver for the agentic LLM judge.

The opening user message carries a pre-rendered flat trace overview, so
the judge can decide on the first turn whether any drill-in tool
(`read` / `scan` / `search`) is needed. The verdict is a tool too
(`submit_verdict`, whose input schema is the verdict schema). The loop
sends `tool_choice="auto"`, the one setting every provider accepts with
reasoning on (Claude 5.x refuses a forced tool choice), so a turn can end
in text: a valid verdict written as text is accepted, any other text gets
a reminder to call a tool. A dedicated wrap-up turn only runs as a
force-finalize when the loop exits via `max_rounds` without a verdict.

Telemetry is emitted via `LOGGER` at the end of each loop run so an
operator running `evaluate()` over a dataset can spot misconfigured
judge models (the design-doc §9 "zero `read` calls on a large trace"
signal in particular).
"""

import collections
import dataclasses
import logging
from typing import Any, Dict, List, Optional, Set, Tuple, Type

import pydantic

import opik
from opik.evaluation.models import base_model
from opik.decorator import context_manager

from . import context
from .tools import registry as tool_registry

LOGGER = logging.getLogger(__name__)

MAX_TOOL_CALL_ROUNDS = 10

VERDICT_TOOL_NAME = "submit_verdict"


# Rewritten from an earlier version that included an "or return your
# verdict now" off-ramp. That branch conflicted with the system prompt's
# "MUST call the indicated tool when you see a truncation hint" rule —
# weaker judge models (gpt-4o-mini class) exploited the conflict by
# duplicating tool calls to trigger this hint, then taking the
# verdict-now license to skip the drill-in. The rewrite removes that
# license and instead points at the most common forward path (`read` on
# a truncation hint), so the path of least resistance is "call a
# different tool", not "give up." See OPIK-6243 PR review transcript.
_DEDUP_HINT_TEMPLATE = (
    "Duplicate call: `{tool_name}` with the same arguments has already been "
    "executed in this loop and the result is unchanged. To make progress, "
    "call a different tool — typically `read(type=..., id=...)` to fetch "
    "content surfaced in a `[TRUNCATED ... — use read(...)]` hint, `scan` "
    "for a specific path, or `search` for a keyword. Repeating this call "
    "cannot produce new information."
)

_NO_TOOL_CALL_HINT = (
    "Your last turn had no tool call, so the evaluation is still open. Call "
    "`read`, `scan` or `search` to inspect the trace, or call `submit_verdict` "
    "with your verdict for every assertion."
)

_VERDICT_SET_ASIDE_HINT = (
    "Verdict not accepted: it was sent in the same turn as lookup tools whose "
    "results you had not seen yet. Review their results, then call "
    "`submit_verdict` again."
)


@dataclasses.dataclass
class LoopTelemetry:
    """Per-loop-run counters surfaced to logs after the wrap-up turn."""

    rounds: int = 0
    tool_calls_by_name: Dict[str, int] = dataclasses.field(
        default_factory=lambda: collections.defaultdict(int)
    )
    # Counts how many tool calls were short-circuited because the model
    # repeated an identical (name, arguments) pair. Useful telemetry for
    # spotting judge models that loop on the overview without drilling in
    # — the failure mode the design doc §9 calls out for `gpt-5-nano`-class
    # models. Counted separately from `tool_calls_by_name` so the
    # registered-execution histogram stays clean.
    duplicate_calls: int = 0


@opik.track(
    ignore_arguments=["model", "registry", "ctx", "response_format"],
)
def run_agentic_judge(
    *,
    model: base_model.OpikBaseModel,
    system_prompt: str,
    user_prompt: str,
    wrapup_instruction: str,
    registry: tool_registry.ToolRegistry,
    ctx: context.TraceToolContext,
    response_format: Type[pydantic.BaseModel],
    overview_truncated: bool = False,
    max_rounds: int = MAX_TOOL_CALL_ROUNDS,
) -> str:
    """Drive the tool-call loop and return the raw verdict JSON.

    Normally this is the raw arguments of the `submit_verdict` call, or a
    turn's text when that text is a valid verdict. If `max_rounds` rounds
    run out first, it is the content of a wrap-up request that forbids tool
    calls (empty string when absent). Caller parses it via the same path the
    one-shot LLMJudge uses.

    Raises whatever the underlying model raises on hard failures — the same
    contract as `LLMJudge._generate_and_parse`.
    """
    tool_specs: List[Any] = registry.specs() + [_verdict_tool_spec(response_format)]
    telemetry = LoopTelemetry()
    # Tracks every (tool_name, arguments) pair seen during this loop run.
    # Second and subsequent occurrences are short-circuited with a hint
    # (see `_DEDUP_HINT_TEMPLATE`) instead of re-executing the tool, which
    # forces forward progress when a judge model loops on the same call.
    # Arguments are compared as raw strings — models emit stable JSON for
    # the same intent, and the worst case of a missed dedup is one extra
    # tool execution, not incorrect behavior.
    seen_calls: Set[Tuple[str, str]] = set()

    messages: List[base_model.ConversationDict] = [
        {"role": "system", "content": system_prompt},
        {"role": "user", "content": user_prompt},
    ]

    def next_turn() -> base_model.ConversationDict:
        response = model.generate_chat_completion(
            messages=messages, tools=tool_specs, tool_choice="auto"
        )
        messages.append(_assistant_message_from_response(response))
        return response

    response = next_turn()
    verdict = _verdict(response, response_format)
    for round_index in range(max_rounds):
        if verdict is not None:
            break

        tool_calls = response.get("tool_calls") or []
        if tool_calls:
            telemetry.rounds += 1
        else:
            messages.append({"role": "user", "content": _NO_TOOL_CALL_HINT})
        for call in tool_calls:
            tool_name = call["function"]["name"]
            arguments = call["function"].get("arguments", "{}")
            if tool_name == VERDICT_TOOL_NAME:
                # Only reached for a verdict mixed with lookups; it was
                # decided before their results, so the model must resubmit.
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": call["id"],
                        "content": _VERDICT_SET_ASIDE_HINT,
                    }
                )
                continue
            telemetry.tool_calls_by_name[tool_name] += 1

            call_key = (tool_name, arguments)
            with context_manager.start_as_current_span(
                name=tool_name,
                type="tool",
                input={"input": arguments},
                metadata={
                    "_agentic_loop_call_key": call_key,
                    "_agentic_loop_round_index": round_index,
                },
            ) as span:
                if call_key in seen_calls:
                    # Same call already executed this loop — short-circuit
                    # with a hint so the model stops re-querying and either
                    # drills in with a different tool/args or finalizes.
                    # Counted separately so the by-name histogram stays an
                    # honest "tool-executed-N-times" record.
                    telemetry.duplicate_calls += 1
                    result = _DEDUP_HINT_TEMPLATE.format(tool_name=tool_name)
                else:
                    seen_calls.add(call_key)
                    result = registry.execute(tool_name, arguments, ctx)
                # Append the tool reply unconditionally: OpenAI (and other
                # providers) reject a conversation where an assistant
                # `tool_calls` block isn't followed by a tool message for
                # every `tool_call_id`. The dedup path still needs to
                # echo *something* back so the conversation stays well-
                # formed; the hint text plays that role.
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": call["id"],
                        "content": result,
                    }
                )
                span.output = {"output": result}

        response = next_turn()
        verdict = _verdict(response, response_format)

    _emit_telemetry(telemetry, overview_truncated=overview_truncated)

    if verdict is not None:
        return verdict

    LOGGER.warning(
        "Agentic judge ended without calling `%s` (rounds=%d, max=%d); "
        "forcing wrap-up.",
        VERDICT_TOOL_NAME,
        telemetry.rounds,
        max_rounds,
    )
    # The last assistant turn's tool calls never got a reply; providers
    # reject a follow-up request until every `tool_call_id` has one.
    for call in response.get("tool_calls") or []:
        messages.append(
            {
                "role": "tool",
                "tool_call_id": call["id"],
                "content": (
                    "Tool call not executed: agentic loop reached "
                    "MAX_TOOL_CALL_ROUNDS. Finalize the verdict now "
                    "based on what you've already observed."
                ),
            }
        )

    messages.append({"role": "user", "content": wrapup_instruction})
    # Anthropic refuses a history with tool calls unless the request
    # defines the tools; "none" keeps the model from calling them.
    tools_kwargs: Dict[str, Any] = (
        {"tools": tool_specs, "tool_choice": "none"}
        if model.supported_features.response_format_with_tools
        else {}
    )
    final = model.generate_chat_completion(
        messages=messages, response_format=response_format, **tools_kwargs
    )
    return final.get("content") or ""


def _verdict_tool_spec(response_format: Type[pydantic.BaseModel]) -> Dict[str, Any]:
    return {
        "type": "function",
        "function": {
            "name": VERDICT_TOOL_NAME,
            "description": (
                "Submit the final verdict for every assertion. Call this as "
                "soon as every assertion is decidable; it ends the evaluation."
            ),
            "parameters": response_format.model_json_schema(),
        },
    }


def _verdict(
    response: base_model.ConversationDict,
    response_format: Type[pydantic.BaseModel],
) -> Optional[str]:
    """The verdict JSON when the turn is a `submit_verdict` call with no other
    tool use, or text that is a valid verdict."""
    tool_calls = response.get("tool_calls") or []
    if tool_calls:
        if all(c["function"]["name"] == VERDICT_TOOL_NAME for c in tool_calls):
            return tool_calls[0]["function"].get("arguments") or "{}"
        return None
    content = response.get("content")
    if not content:
        return None
    try:
        response_format.model_validate_json(content)
    except pydantic.ValidationError:
        return None
    return content


def _emit_telemetry(
    telemetry: LoopTelemetry,
    *,
    overview_truncated: bool,
) -> None:
    """Surface per-run counters and the "low engagement" warning.

    Two log levels:
    - INFO: rounds + tool-call breakdown. Cheap to enable, lets an
      operator see what each judge invocation cost.
    - WARNING: the inline overview was truncated (at least one field
      tripped the sizer's chosen per-field limit) AND the judge never
      called `read` to recover the hidden content. Signals the
      configured model isn't engaging with the tools — the
      `gpt-5-nano`-class failure mode the design doc §9 calls out.
      Suppressed when the overview is rendered at the no-truncation
      tier, where no-`read` is the correct outcome.
    """
    tool_breakdown = ", ".join(
        f"{name}={count}"
        for name, count in sorted(telemetry.tool_calls_by_name.items())
    )
    LOGGER.info(
        "Agentic loop finished: rounds=%d, tool_calls=[%s], duplicates=%d",
        telemetry.rounds,
        tool_breakdown,
        telemetry.duplicate_calls,
    )

    read_engaged = True
    if overview_truncated and telemetry.tool_calls_by_name.get("read", 0) == 0:
        read_engaged = False
        LOGGER.warning(
            "Agentic judge produced a verdict on a truncated overview "
            "without ever calling `read`. The configured judge model may "
            "not be engaging the tools — consider switching models or "
            "checking provider tool-call support."
        )

    opik.opik_context.update_current_span(
        metadata={
            "_agentic_loop_rounds": telemetry.rounds,
            "_agentic_loop_tool_calls": telemetry.tool_calls_by_name,
            "_agentic_loop_duplicate_calls": telemetry.duplicate_calls,
            "_agentic_loop_overview_truncated": overview_truncated,
            "_agentic_loop_read_engaged": read_engaged,
        }
    )


def _assistant_message_from_response(
    response: base_model.ConversationDict,
) -> base_model.ConversationDict:
    """Build the assistant message to re-feed into the next turn.

    Keep role/content/tool_calls and the provider's thinking blocks, which
    Anthropic requires back unchanged on the next turn of a tool loop.
    """
    assistant: base_model.ConversationDict = {"role": "assistant"}
    thinking_blocks = response.get("thinking_blocks")
    if thinking_blocks:
        assistant["thinking_blocks"] = thinking_blocks
    content = response.get("content")
    if content is not None:
        assistant["content"] = content
    tool_calls = response.get("tool_calls")
    if tool_calls:
        assistant["tool_calls"] = tool_calls
    return assistant
