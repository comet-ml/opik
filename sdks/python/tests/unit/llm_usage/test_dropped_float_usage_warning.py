import logging

import pydantic_core
import pytest

from opik import llm_usage
from opik.api_objects import validation_helpers

LOGGER = logging.getLogger(__name__)


@pytest.fixture(autouse=True)
def reset_once_per_process_flag(monkeypatch):
    monkeypatch.setattr(validation_helpers, "_dropped_float_usage_reported", False)


def _warnings(caplog):
    return [r for r in caplog.records if r.levelno == logging.WARNING]


def test_float_usage__unknown_provider__dropped_keys_warned_without_values(caplog):
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={"audio_seconds": 12.5, "video_seconds": 3, "images": 2.25},
            logger=LOGGER,
            provider=None,
        )

    assert result == {"original_usage.video_seconds": 3}
    [record] = _warnings(caplog)
    message = record.getMessage()
    assert "audio_seconds, images" in message
    assert "12.5" not in message
    assert "2.25" not in message


def test_float_usage__warned_once_per_process(caplog):
    with caplog.at_level(logging.WARNING):
        for _ in range(3):
            validation_helpers.validate_and_parse_usage(
                usage={"audio_seconds": 12.5}, logger=LOGGER, provider=None
            )
        validation_helpers.validate_and_parse_usage(
            usage={"other_seconds": 1.5}, logger=LOGGER, provider=None
        )

    assert len(_warnings(caplog)) == 1


def test_float_usage__after_fork__warned_again(caplog):
    with caplog.at_level(logging.WARNING):
        validation_helpers.validate_and_parse_usage(
            usage={"audio_seconds": 12.5}, logger=LOGGER, provider=None
        )
        validation_helpers._reset_dropped_float_usage_after_fork()
        validation_helpers.validate_and_parse_usage(
            usage={"audio_seconds": 12.5}, logger=LOGGER, provider=None
        )

    assert len(_warnings(caplog)) == 2


def test_float_usage__nested_value_of_known_provider__warned_by_flattened_key(caplog):
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={
                "prompt_tokens": 10,
                "completion_tokens": 5,
                "total_tokens": 15,
                "tool_usage": {"search_seconds": 2.5},
            },
            logger=LOGGER,
            provider="openai",
        )

    assert result["prompt_tokens"] == 10
    assert "original_usage.tool_usage.search_seconds" not in result
    [record] = _warnings(caplog)
    assert "tool_usage.search_seconds" in record.getMessage()


def test_float_usage__typed_field_coerced_by_provider_model__not_warned(caplog):
    # OpenAI's usage model reads cached_tokens as an int, so 2.0 is kept as 2.
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={
                "prompt_tokens": 10,
                "completion_tokens": 5,
                "total_tokens": 15,
                "prompt_tokens_details": {"cached_tokens": 2.0},
            },
            logger=LOGGER,
            provider="openai",
        )

    assert result["original_usage.prompt_tokens_details.cached_tokens"] == 2
    assert _warnings(caplog) == []


def test_float_usage__value_kept_in_another_form__not_warned(caplog):
    # Unknown-provider parsing turns a float token total into an int, so nothing
    # the backend needs was lost.
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={"prompt_tokens": 12.0, "completion_tokens": 3},
            logger=LOGGER,
            provider=None,
        )

    assert result["prompt_tokens"] == 12
    assert _warnings(caplog) == []


def test_float_usage__backend_format__dropped_key_warned(caplog):
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={
                "original_usage.prompt_tokens": 3,
                "original_usage.audio_seconds": 1.5,
            },
            logger=LOGGER,
            provider="openai",
        )

    assert result == {"original_usage.prompt_tokens": 3}
    [record] = _warnings(caplog)
    assert "original_usage.audio_seconds" in record.getMessage()


@pytest.mark.parametrize("provider", [None, "openai"])
def test_float_usage__fractional_value_truncated__warned(caplog, provider):
    # The token total survives as an int, but 12.5 -> 12 loses part of it.
    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage={"prompt_tokens": 12.5, "completion_tokens": 3, "total_tokens": 15},
            logger=LOGGER,
            provider=provider,
        )

    assert result["prompt_tokens"] == 12
    [record] = _warnings(caplog)
    message = record.getMessage()
    assert "prompt_tokens" in message
    assert "12.5" not in message


def test_float_usage__opik_usage_with_float_extra__warned(caplog):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "audio_seconds": 1.5}
    )

    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage=usage, logger=LOGGER, provider=None
        )

    assert "original_usage.audio_seconds" not in result
    [record] = _warnings(caplog)
    message = record.getMessage()
    assert "audio_seconds" in message
    assert "1.5" not in message


def test_no_float_usage__opik_usage_with_int_values__not_warned(caplog):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "video_seconds": 8}
    )

    with caplog.at_level(logging.WARNING):
        result = validation_helpers.validate_and_parse_usage(
            usage=usage, logger=LOGGER, provider=None
        )

    assert result["original_usage.video_seconds"] == 8
    assert _warnings(caplog) == []


@pytest.mark.parametrize(
    "usage",
    [
        None,
        {"prompt_tokens": 3, "completion_tokens": 2, "total_tokens": 5},
        {"video_duration_seconds": 8},
        {"flag": True},
    ],
)
def test_no_float_usage__not_warned(caplog, usage):
    with caplog.at_level(logging.WARNING):
        validation_helpers.validate_and_parse_usage(
            usage=usage, logger=LOGGER, provider="openai"
        )

    assert _warnings(caplog) == []


def test_float_usage__provider_usage_cannot_be_dumped__check_skipped(
    caplog, monkeypatch
):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "audio_seconds": 1.5}
    )

    def fail_dump(*args, **kwargs):
        raise pydantic_core.PydanticSerializationError("cycle")

    monkeypatch.setattr(type(usage.provider_usage), "model_dump", fail_dump)

    with caplog.at_level(logging.WARNING):
        validation_helpers.validate_and_parse_usage(
            usage=usage, logger=LOGGER, provider=None
        )

    assert _warnings(caplog) == []


def test_float_usage__provider_usage_fails_unexpectedly__error_raised(monkeypatch):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2}
    )

    def fail_dump(*args, **kwargs):
        raise RuntimeError("bug")

    monkeypatch.setattr(type(usage.provider_usage), "model_dump", fail_dump)

    with pytest.raises(RuntimeError):
        validation_helpers.validate_and_parse_usage(
            usage=usage, logger=LOGGER, provider=None
        )
