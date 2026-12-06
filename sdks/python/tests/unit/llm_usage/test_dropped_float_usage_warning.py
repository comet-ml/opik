import logging

import pytest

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
