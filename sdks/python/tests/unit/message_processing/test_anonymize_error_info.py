"""Anonymizers must redact error messages and tracebacks on every send path."""

import datetime
from unittest import mock

import pytest

import opik.hooks
from opik.anonymizer import anonymizer, factory
from opik.decorator import tracker
from opik.message_processing import messages
from opik.message_processing.batching import batchers
from opik.message_processing.processors import online_message_processor
from opik.rest_api.types import span_write, trace_write

SECRET = "sk-abc123secret"


@pytest.fixture(autouse=True)
def key_anonymizer():
    opik.hooks.clear_anonymizers()
    # Deliberately broad: it would also match "Error" inside the exception type.
    opik.hooks.add_anonymizer(factory.create_anonymizer((r"sk-[a-z0-9]+|Error", "[X]")))
    yield
    opik.hooks.clear_anonymizers()


def error_info():
    return {
        "exception_type": "AuthError",
        "message": f"Invalid API key {SECRET}",
        "traceback": f"call(api_key='{SECRET}')",
    }


def assert_redacted(sent):
    if not isinstance(sent, dict):
        sent = sent.model_dump()
    assert sent["message"] == "Invalid API key [X]"
    assert sent["traceback"] == "call(api_key='[X]')"
    assert sent["exception_type"] == "AuthError"


def message_of(message_class, **extra):
    """Build a message with only the fields this test cares about."""
    message = message_class.__new__(message_class)
    for name in message_class.__dataclass_fields__:
        setattr(message, name, None)
    for name, value in extra.items():
        setattr(message, name, value)
    return message


NOW = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
SPAN = dict(span_id="s", trace_id="t", project_name="p", start_time=NOW, type="general")
TRACE = dict(trace_id="t", project_name="p", start_time=NOW)


@pytest.mark.parametrize(
    "message_class,fields,write_class,batch_class,object_type",
    [
        (
            messages.CreateSpanMessage,
            SPAN,
            span_write.SpanWrite,
            messages.CreateSpansBatchMessage,
            "span",
        ),
        (
            messages.CreateTraceMessage,
            TRACE,
            trace_write.TraceWrite,
            messages.CreateTraceBatchMessage,
            "trace",
        ),
    ],
)
def test_batched_create__error_info_has_secrets__message_and_traceback_redacted(
    message_class, fields, write_class, batch_class, object_type
):
    original = error_info()
    message = message_of(message_class, error_info=original, **fields)

    written = batchers._to_write(
        message, write_class, batch_class.fields_to_anonymize(), object_type
    )

    assert_redacted(written.error_info)
    assert original == error_info()  # the caller's dict is left alone


@pytest.mark.parametrize(
    "message_class,handler,client_call",
    [
        (
            messages.CreateSpanMessage,
            "_process_create_span_message",
            "spans.create_span",
        ),
        (
            messages.UpdateSpanMessage,
            "_process_update_span_message",
            "spans.update_span",
        ),
        (
            messages.CreateTraceMessage,
            "_process_create_trace_message",
            "traces.create_trace",
        ),
        (
            messages.UpdateTraceMessage,
            "_process_update_trace_message",
            "traces.update_trace",
        ),
    ],
)
def test_single_request__error_info_has_secrets__message_and_traceback_redacted(
    message_class, handler, client_call
):
    client = mock.MagicMock()
    processor = online_message_processor.OpikMessageProcessor.__new__(
        online_message_processor.OpikMessageProcessor
    )
    processor._rest_client = client
    processor._max_payload_size_mb = None
    fields = SPAN if "Span" in message_class.__name__ else TRACE

    getattr(processor, handler)(
        message_of(message_class, error_info=error_info(), **fields)
    )

    method = client
    for part in client_call.split("."):
        method = getattr(method, part)
    assert_redacted(method.call_args.kwargs["error_info"])


def test_track__function_raises_with_secret__error_info_redacted_on_trace_and_span(
    fake_backend,
):
    @tracker.track
    def f():
        raise ValueError(f"Invalid API key {SECRET}")

    with pytest.raises(ValueError):
        f()
    tracker.flush_tracker()

    trace = fake_backend.trace_trees[0]
    for error in (trace.error_info, trace.spans[0].error_info):
        assert error["message"] == "Invalid API key [X]"
        assert SECRET not in error["traceback"]
        assert error["exception_type"] == "ValueError"


class _ReturnsDict(anonymizer.Anonymizer):
    def anonymize(self, data, **kwargs):
        return (
            {"not": "text"}
            if kwargs.get("field_name", "").startswith("error_info")
            else data
        )


def test_batched_create__anonymizer_returns_non_text__error_text_replaced_and_span_not_dropped():
    opik.hooks.clear_anonymizers()
    opik.hooks.add_anonymizer(_ReturnsDict())
    message = message_of(messages.CreateSpanMessage, error_info=error_info(), **SPAN)

    written = batchers._to_write(
        message,
        span_write.SpanWrite,
        messages.CreateSpansBatchMessage.fields_to_anonymize(),
        "span",
    )

    assert written.error_info.message == "[redacted]"
    assert written.error_info.traceback == "[redacted]"
    assert written.error_info.exception_type == "AuthError"
    assert SECRET not in written.model_dump_json()
