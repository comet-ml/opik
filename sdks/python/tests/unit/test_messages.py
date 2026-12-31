from datetime import datetime
from threading import RLock

from opik.message_processing import messages


def test_messages__all_fields_are_serializable():
    payload_dict = {
        "trace_id": "1234",
        "project_name": "TestProject",
        "name": "TestName",
        "start_time": datetime.now(),
        "end_time": None,
        "input": {"key": "value"},
        "output": None,
        "metadata": None,
        "tags": None,
        "error_info": None,
        "thread_id": None,
        "last_updated_at": datetime.now(),
        "source": "sdk",
        "environment": None,
    }

    message = messages.CreateTraceMessage(**payload_dict)

    result = message.as_payload_dict()
    payload_dict["id"] = payload_dict.pop("trace_id")

    assert result == payload_dict


def test_messages__not_all_fields_are_serializable():
    """
    Even if not all fields of the message are serializable, as_payload_dict() should still work
    """
    non_serializable_lock = RLock()

    payload_dict = {
        "trace_id": "1234",
        "project_name": "TestProject",
        "name": "TestName",
        "start_time": datetime.now(),
        "end_time": None,
        "input": {"key": "value"},
        "output": {
            "key": "value",
            "lock": non_serializable_lock,
        },
        "metadata": None,
        "tags": None,
        "error_info": None,
        "thread_id": None,
        "last_updated_at": datetime.now(),
        "source": "sdk",
        "environment": None,
    }

    message = messages.CreateTraceMessage(**payload_dict)

    result = message.as_payload_dict()
    payload_dict["id"] = payload_dict.pop("trace_id")

    assert result == payload_dict


def _nested_metadata():
    return {"retrieval": {"top_k": 1}}


def test_create_trace_message__caller_mutates_nested_metadata__message_keeps_original_values():
    metadata = _nested_metadata()
    message = messages.CreateTraceMessage(
        trace_id="1234",
        project_name="TestProject",
        name="TestName",
        start_time=datetime.now(),
        end_time=None,
        input=None,
        output=None,
        metadata=metadata,
        tags=None,
        error_info=None,
        thread_id=None,
        last_updated_at=datetime.now(),
        source="sdk",
    )

    metadata["retrieval"]["top_k"] = 99
    metadata["extra"] = True

    assert message.metadata == {"retrieval": {"top_k": 1}}
    assert message.metadata is not metadata
    assert message.metadata["retrieval"] is not metadata["retrieval"]


def test_update_trace_message__caller_mutates_nested_metadata__message_keeps_original_values():
    metadata = _nested_metadata()
    message = messages.UpdateTraceMessage(
        trace_id="1234",
        project_name="TestProject",
        end_time=None,
        input=None,
        output=None,
        metadata=metadata,
        tags=None,
        error_info=None,
        thread_id=None,
        source="sdk",
    )

    metadata["retrieval"]["top_k"] = 99
    metadata["extra"] = True

    assert message.metadata == {"retrieval": {"top_k": 1}}
    assert message.metadata is not metadata
    assert message.metadata["retrieval"] is not metadata["retrieval"]


def test_create_span_message__caller_mutates_nested_metadata__message_keeps_original_values():
    metadata = _nested_metadata()
    message = messages.CreateSpanMessage(
        span_id="span-1",
        trace_id="1234",
        project_name="TestProject",
        parent_span_id=None,
        name="TestSpan",
        start_time=datetime.now(),
        end_time=None,
        input=None,
        output=None,
        metadata=metadata,
        tags=None,
        type="general",
        usage=None,
        model=None,
        provider=None,
        error_info=None,
        total_cost=None,
        last_updated_at=datetime.now(),
        source="sdk",
    )

    metadata["retrieval"]["top_k"] = 99
    metadata["extra"] = True

    assert message.metadata == {"retrieval": {"top_k": 1}}
    assert message.metadata is not metadata
    assert message.metadata["retrieval"] is not metadata["retrieval"]


def test_update_span_message__caller_mutates_nested_metadata__message_keeps_original_values():
    metadata = _nested_metadata()
    message = messages.UpdateSpanMessage(
        span_id="span-1",
        parent_span_id=None,
        trace_id="1234",
        project_name="TestProject",
        end_time=None,
        input=None,
        output=None,
        metadata=metadata,
        tags=None,
        usage=None,
        model=None,
        provider=None,
        error_info=None,
        total_cost=None,
        source="sdk",
    )

    metadata["retrieval"]["top_k"] = 99
    metadata["extra"] = True

    assert message.metadata == {"retrieval": {"top_k": 1}}
    assert message.metadata is not metadata
    assert message.metadata["retrieval"] is not metadata["retrieval"]
