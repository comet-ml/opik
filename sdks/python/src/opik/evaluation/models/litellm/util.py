"""Utility helpers shared across LiteLLM models."""

from __future__ import annotations

import itertools
import re
from typing import Any, Callable, Dict, Optional, Set

SAMPLING_PARAMS = ("temperature", "top_p", "top_k")

_OPENAI_GPT_VERSION = re.compile(r"^gpt-(\d+)(?:\.(\d+))?(?![\d.])")

# Routes that forward OpenAI's own model names. Kept out of _normalize_model_name
# on purpose: is_openai_gpt_5_4_plus must not match them, because LiteLLM's
# Responses bridge for tool calls exists only on the direct OpenAI route.
_ROUTING_PREFIXES = ("openrouter/", "azure/")

# "Function calling with a response mime type: 'application/json' is unsupported"
# on Google AI Studio and Vertex AI; Gemini 3 takes both.
_RESPONSE_FORMAT_WITH_TOOLS_REFUSED = re.compile(r"^gemini-[12](?:[.-]|$)")


def coerce_temperature_to_float(value: Any) -> Optional[float]:
    """Normalize a `temperature` value to a float.

    LiteLLM accepts `temperature` as int, float, or numeric string and
    coerces internally before the API call. Conflict-resolution code
    (e.g. "drop X when temperature is non-1") needs the same coercion
    to avoid false positives from string forms like ``"1"`` / ``"1.0"``.
    Returns ``None`` when the value can't be coerced — callers should
    treat that as "type mismatch, fall back to keeping the param" so a
    bad input doesn't *also* trigger a silent drop of an unrelated
    parameter.
    """
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def normalise_choice(choice: Any) -> Dict[str, Any]:
    """Produce a dict view of a LiteLLM choice regardless of response type.

    LiteLLM may return raw dicts, Pydantic models, or dataclasses. Normalising to a
    dict here keeps downstream parsing logic consistent and backwards compatible with
    older client versions.
    """

    if isinstance(choice, dict):
        return choice
    if hasattr(choice, "model_dump") and callable(choice.model_dump):
        try:
            return choice.model_dump()
        except TypeError:
            pass
    normalised: Dict[str, Any] = {}
    message = getattr(choice, "message", None)
    if message is not None:
        normalised["message"] = message
    logprobs = getattr(choice, "logprobs", None)
    if logprobs is not None:
        normalised["logprobs"] = logprobs
    return normalised


def apply_model_specific_filters(
    model_name: str,
    params: Dict[str, Any],
    already_warned: Set[str],
    warn: Callable[[str, Any], None],
) -> None:
    """Adjust/drop params for specific model families before calling LiteLLM.

    Currently handles:
    - Models LiteLLM's model map marks with ``supports_sampling_params: false``
      (Claude Opus 4.7+, Claude 5.x): temperature, top_p and top_k are dropped.
    - GPT-5 / GPT-6, also behind OpenRouter or Azure: only honour temperature=1
      and do not return log probabilities.
    - Bedrock GPT-5.x / GPT-6: same as GPT-5, and temperature is dropped even at 1
    - Claude Opus 4.7 and later (Opus 4.8, Claude 5 family): only accept the default
      temperature (1) and reject `top_p` / `top_k`
    - DashScope Qwen: enforces constraints for logprobs / top_logprobs
    """
    normalized_model_name = _normalize_model_name(model_name)

    if rejects_sampling_params(model_name):
        _drop_unsupported_params_with_warning(
            params,
            [(param, params[param]) for param in SAMPLING_PARAMS if param in params],
            already_warned,
            warn,
        )

    if _vendor_model_name(model_name).startswith(("gpt-5", "gpt-6")):
        _apply_gpt5_filters(params, already_warned, warn)
        return

    if _is_bedrock_openai_gpt_model(model_name):
        _apply_gpt5_filters(params, already_warned, warn)
        # Bedrock Converse rejects the temperature field for these models at any
        # value, 1 included; the OpenAI-format routes (e.g. bedrock_mantle/) accept
        # only the default while reasoning is on. Omitting it gives the default (1).
        params.pop("temperature", None)
        return

    if is_claude_default_temperature_only_model(model_name):
        apply_default_temperature_only_filter(params, already_warned, warn)
        return

    if normalized_model_name.startswith("dashscope/"):
        _apply_qwen_dashscope_filters(params, already_warned, warn)
        return


def rejects_sampling_params(model_name: str) -> bool:
    import litellm

    model_cost = getattr(litellm, "model_cost", None) or {}
    # The map keys most routed names without their route (bare Anthropic ids,
    # Bedrock ids without `bedrock/converse/`), so the most specific suffix of
    # the name that the map knows decides.
    parts = model_name.split("/")
    for start in range(len(parts)):
        info = model_cost.get("/".join(parts[start:]))
        if isinstance(info, dict):
            return info.get("supports_sampling_params") is False
    return False


def takes_reasoning_effort(model_name: str) -> bool:
    # Ollama turns any effort into `think`, which models that can't think reject.
    import litellm

    try:
        return bool(litellm.supports_reasoning(model=model_name))
    except Exception:
        return False


# Ascending. LiteLLM's model map says which of these a model takes or refuses
# (`supports_<level>_reasoning_effort`), so a refused level has known neighbours.
REASONING_EFFORT_LEVELS = ("none", "minimal", "low", "medium", "high", "xhigh", "max")


def reasoning_effort_verdicts(model_name: str) -> Dict[str, Optional[bool]]:
    """Per level, what LiteLLM's model map says about the model: True or False
    where it says, None where it says nothing or does not know the model."""
    import litellm

    try:
        info = litellm.get_model_info(model_name)
    except Exception:
        return {level: None for level in REASONING_EFFORT_LEVELS}
    verdicts: Dict[str, Optional[bool]] = {}
    for level in REASONING_EFFORT_LEVELS:
        value = info.get(f"supports_{level}_reasoning_effort")
        verdicts[level] = value if isinstance(value, bool) else None
    return verdicts


def nearest_taken_reasoning_effort(model_name: str, effort: Any) -> Any:
    """`effort` unless LiteLLM's model map says this model refuses it; then the
    nearest level the map does not refuse, the lower neighbour first, so the
    caller's intent survives a model change: gpt-6 takes "none" where gpt-5
    took "minimal". A level the map says nothing about is passed through."""
    if effort not in REASONING_EFFORT_LEVELS:
        return effort
    verdicts = reasoning_effort_verdicts(model_name)
    if verdicts[effort] is not False:
        return effort
    index = REASONING_EFFORT_LEVELS.index(effort)
    lower = reversed(REASONING_EFFORT_LEVELS[:index])
    higher = REASONING_EFFORT_LEVELS[index + 1 :]
    by_distance = [
        level
        for pair in itertools.zip_longest(lower, higher)
        for level in pair
        if level is not None
    ]
    for wanted in (True, None):
        for level in by_distance:
            if verdicts[level] is wanted:
                return level
    return effort


def refused_param(error: Exception, sent_params: Dict[str, Any]) -> Optional[str]:
    # LiteLLM's model map lists logprobs for some models whose API refuses them
    # (e.g. gemini-3.5-flash-lite on Vertex AI), so the refusal is the only
    # reliable signal.
    if sent_params.get("logprobs") and "logprob" in str(error).lower():
        return "logprobs"
    return None


def takes_response_format_with_tools(model_name: str) -> bool:
    vendor_model_name = model_name.rsplit("/", 1)[-1]
    return _RESPONSE_FORMAT_WITH_TOOLS_REFUSED.match(vendor_model_name) is None


def is_openai_gpt_5_4_plus(model_name: str) -> bool:
    match = _OPENAI_GPT_VERSION.match(_normalize_model_name(model_name))
    if match is None:
        return False
    return (int(match.group(1)), int(match.group(2) or 0)) >= (5, 4)


def _normalize_model_name(model_name: str) -> str:
    """Normalize provider-prefixed model names for capability checks."""
    if "/" not in model_name:
        return model_name

    provider, model_without_provider = model_name.split("/", 1)
    if provider in ("openai", "anthropic"):
        return model_without_provider

    return model_name


def _vendor_model_name(model_name: str) -> str:
    """The vendor's own model name behind a routing prefix, e.g.
    openrouter/openai/gpt-6-luna -> gpt-6-luna."""
    for route in _ROUTING_PREFIXES:
        if model_name.startswith(route):
            return _normalize_model_name(model_name[len(route) :])
    return _normalize_model_name(model_name)


def _is_bedrock_openai_gpt_model(model_name: str) -> bool:
    """Match Bedrock OpenAI GPT-5.x / GPT-6 names on LiteLLM's Bedrock providers.

    e.g. bedrock/us.openai.gpt-5.6-sol, bedrock/converse/global.openai.gpt-6-sol,
    bedrock_mantle/openai.gpt-6-sol.
    gpt-oss (openai.gpt-oss-...) is not matched; it accepts temperature.
    """
    if not model_name.startswith(("bedrock/", "bedrock_mantle/")):
        return False
    base_model_name = model_name.rpartition("openai.")[2]
    return base_model_name.startswith(("gpt-5", "gpt-6"))


_CLAUDE_DEFAULT_TEMPERATURE_ONLY_PREFIXES = (
    "claude-opus-4-7",
    "claude-opus-4-8",
    "claude-opus-5",
    "claude-sonnet-5",
    "claude-haiku-5",
    "claude-fable-5",
)


def is_claude_default_temperature_only_model(model_name: str) -> bool:
    """Match Claude models that reject a non-default temperature.

    Covers the bare id, provider-qualified names (anthropic/claude-opus-4-7) and
    Bedrock names that keep a geo/vendor segment
    (bedrock/us.anthropic.claude-opus-4-7, bedrock/global.anthropic.claude-opus-5).
    """
    base_model_name = model_name.rsplit("/", 1)[-1].rpartition("anthropic.")[2]
    return base_model_name.startswith(_CLAUDE_DEFAULT_TEMPERATURE_ONLY_PREFIXES)


def apply_default_temperature_only_filter(
    params: Dict[str, Any],
    already_warned: Set[str],
    warn: Callable[[str, Any], None],
) -> None:
    """Drop `temperature` unless it is the default (1), and drop `top_p` / `top_k`.

    Shared with the native Anthropic adapter, which reaches these models
    without going through LiteLLM.
    """
    unsupported: list[tuple[str, Any]] = []

    if "temperature" in params:
        value = params["temperature"]
        numeric_value = coerce_temperature_to_float(value)
        if numeric_value is None or abs(numeric_value - 1.0) > 1e-6:
            unsupported.append(("temperature", value))

    for param in ("top_p", "top_k"):
        if param in params:
            unsupported.append((param, params[param]))

    _drop_unsupported_params_with_warning(
        params,
        unsupported,
        already_warned,
        warn,
    )


def _apply_gpt5_filters(
    params: Dict[str, Any],
    already_warned: Set[str],
    warn: Callable[[str, Any], None],
) -> None:
    """Apply GPT-5 specific parameter filters.

    Only honours temperature=1 and does not return log probabilities.
    Removing those eagerly avoids provider errors while the callback surfaces a
    one-time warning to the caller.
    """

    unsupported: list[tuple[str, Any]] = []

    if "temperature" in params:
        value = params["temperature"]
        numeric_value = coerce_temperature_to_float(value)
        if numeric_value is None or abs(numeric_value - 1.0) > 1e-6:
            unsupported.append(("temperature", value))

    for param in ("logprobs", "top_logprobs"):
        if param in params:
            unsupported.append((param, params[param]))

    _drop_unsupported_params_with_warning(
        params,
        unsupported,
        already_warned,
        warn,
    )


def _apply_qwen_dashscope_filters(
    params: Dict[str, Any],
    already_warned: Set[str],
    warn: Callable[[str, Any], None],
) -> None:
    """Apply Qwen/DashScope specific parameter filters.

    Does not return log probabilities.
    """

    unsupported: list[tuple[str, Any]] = []

    for param in ("logprobs", "top_logprobs"):
        if param in params:
            unsupported.append((param, params[param]))

    _drop_unsupported_params_with_warning(
        params,
        unsupported,
        already_warned,
        warn,
    )


def _drop_unsupported_params_with_warning(
    params: Dict[str, Any],
    unsupported_params: list[tuple[str, Any]],
    already_warned: Set[str],
    warn: Callable[[str, Any], None],
) -> None:
    """Remove unsupported params and emit warnings once per param name."""
    for param, value in unsupported_params:
        params.pop(param, None)
        if param in already_warned:
            continue
        warn(param, value)
        already_warned.add(param)
