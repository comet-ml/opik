"""Scoring strategy selection for LLMJudge.

Decides whether a judge call should go through the single-pass path or
the agentic tool-call loop. Lives next to `metric.py` so the fast path
doesn't import any `agentic/` submodule — `NeverAgentic` never reaches
into the agentic package.
"""

import abc
import enum
from typing import Any, List, Literal, Union

from . import config as llm_judge_config


class ScoringToolStrategy(str, enum.Enum):
    ONE_SHOT = "one_shot"
    AGENTIC = "agentic"


ScoringToolStrategyMode = Literal["auto", "always", "never"]


class ScoringToolStrategySelector(abc.ABC):
    """Decides whether one call should be one-shot or agentic."""

    @abc.abstractmethod
    def select(
        self,
        *,
        trace_tool_context: Any,
        model_name: str,
        assertions: List[str],
    ) -> ScoringToolStrategy:
        raise NotImplementedError


class AlwaysAgentic(ScoringToolStrategySelector):
    """Agentic for every model. `LLMJudge.score` still runs one-shot when the
    call has no trace context to inspect."""

    def select(self, **_: Any) -> ScoringToolStrategy:
        return ScoringToolStrategy.AGENTIC


class NeverAgentic(ScoringToolStrategySelector):
    def select(self, **_: Any) -> ScoringToolStrategy:
        return ScoringToolStrategy.ONE_SHOT


# Rough fixed overhead for the LLM-judge prompt: system prompt +
# assertion list + JSON response schema. Pessimistic on purpose — better
# to over-reserve than to push a trace over the wire that won't fit.
_PROMPT_OVERHEAD_TOKENS = 1_500


# Default headroom: reserve half the context window for the model's own
# reasoning/response. Callers tuning cost vs. quality can override by
# passing `safety_factor` to `compute_budget_tokens`.
_DEFAULT_SAFETY_FACTOR = 0.5

# For models LiteLLM's model map does not know: small enough for local models.
_FALLBACK_CONTEXT_WINDOW = 16_000


def _context_window(model_name: str) -> int:
    import litellm

    try:
        max_input_tokens = litellm.get_model_info(model_name).get("max_input_tokens")
    except Exception:
        return _FALLBACK_CONTEXT_WINDOW
    if isinstance(max_input_tokens, int) and max_input_tokens > 0:
        return max_input_tokens
    return _FALLBACK_CONTEXT_WINDOW


def compute_budget_tokens(
    model_name: str,
    *,
    safety_factor: float = _DEFAULT_SAFETY_FACTOR,
    prompt_overhead_tokens: int = _PROMPT_OVERHEAD_TOKENS,
) -> int:
    """Tokens available for the agentic-judge inline overview.

    `context_window * safety_factor - prompt_overhead_tokens`, with the
    context window from LiteLLM's model map. The agentic overview sizer
    uses this to decide how rich the inline trace summary can be before
    falling back to compressed views.
    """
    if not 0.0 < safety_factor <= 1.0:
        raise ValueError("safety_factor must be in (0, 1]")
    return int(_context_window(model_name) * safety_factor) - prompt_overhead_tokens


def make_selector(
    mode_or_selector: Union[ScoringToolStrategyMode, ScoringToolStrategySelector],
) -> ScoringToolStrategySelector:
    """Resolve a user-facing value into a selector instance.

    Accepts either the string mode (`"auto"`, `"always"`, `"never"`) or
    a pre-built selector so power users can inject their own.
    """
    if isinstance(mode_or_selector, ScoringToolStrategySelector):
        return mode_or_selector
    # "always" predates the model-independent "auto" and now means the same.
    if mode_or_selector in ("auto", "always"):
        return AlwaysAgentic()
    if mode_or_selector == "never":
        return NeverAgentic()
    raise ValueError(
        f"Unknown scoring strategy {mode_or_selector!r}; "
        f"expected one of 'auto', 'always', 'never' or a ScoringToolStrategySelector instance"
    )


# Re-export for callers that want the default model name without
# pulling `config` directly.
DEFAULT_MODEL_NAME = llm_judge_config.DEFAULT_MODEL_NAME
