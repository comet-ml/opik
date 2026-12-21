import datetime
from typing import Any, Iterator
from unittest import mock

import pytest

import opik
from opik.anonymizer import anonymizer, factory
from opik.decorator import tracker
from opik.message_processing import encoder_helpers, messages
from opik.message_processing.processors import online_message_processor

EMAIL_REGEX = r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"
EMAIL = "jane.doe@example.com"


@pytest.fixture
def email_anonymizer() -> Iterator[None]:
    opik.hooks.add_anonymizer(
        factory.create_anonymizer([{"regex": EMAIL_REGEX, "replace": "[EMAIL]"}])
    )
    yield
    opik.hooks.clear_anonymizers()


class _WholeFieldAnonymizer(anonymizer.Anonymizer):
    def anonymize(self, data: Any, **kwargs: Any) -> Any:
        return "[REDACTED]"


def test_anonymize_encoded_obj__error_info__only_message_and_traceback_anonymized():
    rules = factory.create_anonymizer(
        [
            {"regex": EMAIL_REGEX, "replace": "[EMAIL]"},
            {"regex": "ValueError", "replace": "[TYPE]"},
        ]
    )
    obj = {
        "error_info": {
            "exception_type": "ValueError",
            "message": f"bad user {EMAIL}",
            "traceback": f"ValueError: bad user {EMAIL}",
        }
    }

    result = encoder_helpers.anonymize_encoded_obj(
        obj=obj,
        fields_to_anonymize={"error_info"},
        anonymizers=[rules],
        object_type="span",
    )

    assert result["error_info"] == {
        "exception_type": "ValueError",
        "message": "bad user [EMAIL]",
        "traceback": "[TYPE]: bad user [EMAIL]",
    }


def test_anonymize_encoded_obj__error_info__field_name_names_the_string():
    seen = []

    class _Recording(anonymizer.Anonymizer):
        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            seen.append(kwargs["field_name"])
            return data

    encoder_helpers.anonymize_encoded_obj(
        obj={"error_info": {"exception_type": "E", "message": "m", "traceback": "t"}},
        fields_to_anonymize={"error_info"},
        anonymizers=[_Recording()],
        object_type="trace",
    )

    assert sorted(seen) == ["error_info.message", "error_info.traceback"]


def test_track__function_raises__error_info_anonymized_in_span_and_trace(
    fake_backend, email_anonymizer
):
    @tracker.track
    def f(x):
        raise ValueError(f"bad user {EMAIL}")

    with pytest.raises(ValueError):
        f(1)
    tracker.flush_tracker()

    for tree in (fake_backend.trace_trees[0], fake_backend.span_trees[0]):
        assert tree.error_info["exception_type"] == "ValueError"
        assert tree.error_info["message"] == "bad user [EMAIL]"
        assert EMAIL not in tree.error_info["traceback"]
        assert "[EMAIL]" in tree.error_info["traceback"]


def test_track__whole_field_anonymizer_and_function_raises__span_and_trace_kept(
    fake_backend,
):
    @tracker.track
    def f(x):
        raise ValueError(f"bad user {EMAIL}")

    opik.hooks.add_anonymizer(_WholeFieldAnonymizer())
    try:
        with pytest.raises(ValueError):
            f(1)
        tracker.flush_tracker()
    finally:
        opik.hooks.clear_anonymizers()

    assert len(fake_backend.trace_trees) == 1
    assert len(fake_backend.span_trees) == 1
    for tree in (fake_backend.trace_trees[0], fake_backend.span_trees[0]):
        assert tree.error_info == {
            "exception_type": "ValueError",
            "message": "[REDACTED]",
            "traceback": "[REDACTED]",
        }


def _update_span_message(error_info):
    return messages.UpdateSpanMessage(
        span_id="span-id",
        parent_span_id=None,
        trace_id="trace-id",
        project_name="project",
        end_time=datetime.datetime.now(),
        input=None,
        output=None,
        metadata=None,
        tags=None,
        usage=None,
        model=None,
        provider=None,
        error_info=error_info,
        total_cost=None,
        source="sdk",
    )


def _update_trace_message(error_info):
    return messages.UpdateTraceMessage(
        trace_id="trace-id",
        project_name="project",
        end_time=datetime.datetime.now(),
        input=None,
        output=None,
        metadata=None,
        tags=None,
        error_info=error_info,
        thread_id=None,
        source="sdk",
    )


@pytest.mark.parametrize(
    "make_message,rest_call",
    [
        (_update_span_message, ("spans", "update_span")),
        (_update_trace_message, ("traces", "update_trace")),
    ],
)
def test_message_processor__update_with_error_info__error_info_anonymized(
    make_message, rest_call, email_anonymizer
):
    rest_client = mock.Mock()
    processor = online_message_processor.OpikMessageProcessor(
        rest_client=rest_client,
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=mock.Mock(),
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )
    message = make_message(
        {
            "exception_type": "ValueError",
            "message": f"bad user {EMAIL}",
            "traceback": f"tb {EMAIL}",
        }
    )

    processor.process(message)

    resource, method = rest_call
    sent = getattr(getattr(rest_client, resource), method).call_args.kwargs
    assert sent["error_info"] == {
        "exception_type": "ValueError",
        "message": "bad user [EMAIL]",
        "traceback": "tb [EMAIL]",
    }
