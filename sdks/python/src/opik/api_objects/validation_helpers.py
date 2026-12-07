import logging
import os
import threading
from typing import Any, Optional, cast, Union, Dict, List

import pydantic_core

from ..types import BatchFeedbackScoreDict
from ..validation import feedback_score as feedback_score_validator
from .. import dict_utils, logging_messages, llm_usage
from opik.types import LLMProvider

LOGGER = logging.getLogger(__name__)

_ORIGINAL_USAGE_PREFIX = "original_usage."

_dropped_float_usage_lock = threading.Lock()
_dropped_float_usage_reported = False


def _reset_dropped_float_usage_after_fork() -> None:
    global _dropped_float_usage_lock, _dropped_float_usage_reported
    _dropped_float_usage_lock = threading.Lock()
    _dropped_float_usage_reported = False


if hasattr(os, "register_at_fork"):
    os.register_at_fork(after_in_child=_reset_dropped_float_usage_after_fork)


def _is_already_backend_format(usage: Dict[str, Any]) -> bool:
    """Check if usage dict is already in backend-compatible format.

    Backend format has 'original_usage.' prefixed keys for provider-specific data.
    This is used to detect usage data from exports that should be passed through
    without reprocessing.
    """
    return any(key.startswith(_ORIGINAL_USAGE_PREFIX) for key in usage.keys())


def validate_and_parse_usage(
    usage: Any,
    logger: logging.Logger,
    provider: Optional[Union[LLMProvider, str]],
) -> Optional[Dict[str, int]]:
    parsed = _parse_usage(usage=usage, logger=logger, provider=provider)
    _warn_once_if_float_usage_dropped(usage=usage, parsed=parsed, logger=logger)
    return parsed


def _parse_usage(
    usage: Any,
    logger: logging.Logger,
    provider: Optional[Union[LLMProvider, str]],
) -> Optional[Dict[str, int]]:
    if isinstance(usage, llm_usage.OpikUsage):
        return usage.to_backend_compatible_full_usage_dict()

    if usage is None:
        return usage

    # Check if usage is already in backend format (from export/import)
    # If so, return it as-is to preserve the original values
    if isinstance(usage, dict) and _is_already_backend_format(usage):
        # Filter to only keep integer values as expected by backend
        return {k: v for k, v in usage.items() if isinstance(v, int)}

    unknown_provider = (provider is None) or (not LLMProvider.has_value(provider))

    if unknown_provider:
        return _parse_usage_of_unknown_provider(usage, logger)

    provider = LLMProvider(provider)

    try:
        opik_usage = llm_usage.build_opik_usage(provider=provider, usage=usage)
        return opik_usage.to_backend_compatible_full_usage_dict()
    except Exception:
        return _parse_usage_of_unknown_provider(usage, logger)


def _parse_usage_of_unknown_provider(
    usage: Any, logger: logging.Logger
) -> Optional[Dict[str, int]]:
    opik_usage = llm_usage.build_opik_usage_from_unknown_provider(usage)
    if opik_usage is None:
        return None

    try:
        return opik_usage.to_backend_compatible_full_usage_dict()
    except Exception:
        # Flattening walks the provider payload, so pathological input (deep or
        # cyclic nesting -> RecursionError) can still fail here even though parsing
        # succeeded. This is the best-effort path and it is reached with arbitrary
        # caller data from `Opik.span(usage=...)`: the usage is droppable, the span
        # it rides on is not. Type only, never the value.
        logger.error(
            "Failed to serialize token usage of an unknown provider (received %s)",
            type(usage).__name__,
            exc_info=True,
        )
        return None


def _warn_once_if_float_usage_dropped(
    usage: Any, parsed: Optional[Dict[str, int]], logger: logging.Logger
) -> None:
    # The backend stores whole numbers only, so a dropped float leaves the span
    # priced as if that usage never happened. Only keys are logged: usage is
    # arbitrary caller data.
    global _dropped_float_usage_reported

    if _dropped_float_usage_reported:
        return

    source = _usage_as_dict(usage)
    if source is None:
        return

    dropped = _dropped_float_keys(usage=source, parsed=parsed or {})
    if not dropped:
        return

    with _dropped_float_usage_lock:
        if _dropped_float_usage_reported:
            return
        _dropped_float_usage_reported = True

    logger.warning(logging_messages.FLOAT_USAGE_VALUES_DROPPED, ", ".join(dropped))


def _usage_as_dict(usage: Any) -> Optional[Dict[str, Any]]:
    if isinstance(usage, dict):
        return usage

    if isinstance(usage, llm_usage.OpikUsage):
        # The typed token fields are ints already; floats can only ride on the
        # provider usage (as extras), which flattens under ``original_usage.``.
        try:
            return usage.provider_usage.model_dump()
        except pydantic_core.PydanticSerializationError:
            # An extra that can't be dumped, such as a cycle: the warning is
            # skipped rather than failing the span over a log line.
            LOGGER.debug(
                "Unreadable provider usage, float check skipped", exc_info=True
            )
            return None

    return None


def _dropped_float_keys(usage: Dict[str, Any], parsed: Dict[str, int]) -> List[str]:
    try:
        flat = dict_utils.flatten_dict(d=usage, parent_key="", delim=".")
    except RecursionError:
        # Cyclic or very deep input: parsing already reports it, and a warning is
        # not worth a second traceback.
        return []

    return sorted(
        key
        for key, value in flat.items()
        if isinstance(value, float) and not _float_kept(key, value, parsed)
    )


def _float_kept(key: str, value: float, parsed: Dict[str, int]) -> bool:
    # Kept only if the parsed value is equal, so 12.0 -> 12 is fine but a 12.5
    # truncated to 12 still counts as dropped.
    return any(
        parsed.get(parsed_key) == value
        for parsed_key in (key, f"{_ORIGINAL_USAGE_PREFIX}{key}")
    )


def validate_feedback_score(
    feedback_score: Any, logger: logging.Logger
) -> Optional[BatchFeedbackScoreDict]:
    feedback_score_validator_ = feedback_score_validator.FeedbackScoreValidator(
        feedback_score
    )

    if feedback_score_validator_.validate().failed():
        logger.warning(
            logging_messages.INVALID_FEEDBACK_SCORE_WILL_NOT_BE_LOGGED,
            feedback_score,
            feedback_score_validator_.failure_reason_message(),
        )
        return None

    return cast(BatchFeedbackScoreDict, feedback_score)


def validate_bounded_positive_int(
    value: Any, name: str, maximum: Optional[int] = None
) -> None:
    """Raise ``ValueError`` unless ``value`` is a positive int within ``maximum``."""
    if isinstance(value, bool) or not isinstance(value, int) or value < 1:
        raise ValueError(f"{name} must be a positive integer")
    if maximum is not None and value > maximum:
        raise ValueError(f"{name} must not exceed {maximum}, got {value}")
