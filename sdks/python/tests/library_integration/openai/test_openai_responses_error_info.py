"""Offline regression tests for OpenAI Responses API failed responses (`error_info`)."""

from __future__ import annotations

import json
from typing import Any, Dict, List, Optional

import httpx
import openai
import pydantic
import pytest

import opik
from opik.integrations.openai import track_openai


def _base_response_payload(
    *,
    status: str = "failed",
    error: Optional[Dict[str, Any]] = None,
    usage: Optional[Dict[str, Any]] = None,
    output: Optional[List[Dict[str, Any]]] = None,
    incomplete_details: Optional[Dict[str, Any]] = None,
    response_id: str = "resp_test_1",
    model: str = "gpt-4.1",
) -> Dict[str, Any]:
    return {
        "id": response_id,
        "object": "response",
        "created_at": 1700000000,
        "model": model,
        "status": status,
        "error": error,
        "incomplete_details": incomplete_details,
        "instructions": None,
        "max_output_tokens": None,
        "output": [] if output is None else output,
        "parallel_tool_calls": True,
        "temperature": 1.0,
        "text": {"format": {"type": "text"}},
        "tool_choice": "auto",
        "tools": [],
        "top_p": 1.0,
        "usage": usage,
    }


def _sse_body(events: List[Dict[str, Any]]) -> bytes:
    chunks = []
    for event in events:
        event_type = event["type"]
        chunks.append(f"event: {event_type}\ndata: {json.dumps(event)}\n\n")
    return "".join(chunks).encode("utf-8")


def _failed_sse_events(
    *,
    error: Optional[Dict[str, Any]],
    usage: Optional[Dict[str, Any]] = None,
    output: Optional[List[Dict[str, Any]]] = None,
) -> List[Dict[str, Any]]:
    created = _base_response_payload(
        status="in_progress", error=None, usage=None, output=[]
    )
    failed = _base_response_payload(
        status="failed", error=error, usage=usage, output=output
    )
    return [
        {"type": "response.created", "sequence_number": 0, "response": created},
        {"type": "response.failed", "sequence_number": 1, "response": failed},
    ]


def _make_sync_client(handler: Any) -> openai.OpenAI:
    http_client = httpx.Client(transport=httpx.MockTransport(handler))
    return track_openai(openai.OpenAI(api_key="test-key", http_client=http_client))


def _make_async_client(handler: Any) -> openai.AsyncOpenAI:
    http_client = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    return track_openai(openai.AsyncOpenAI(api_key="test-key", http_client=http_client))


def _json_response(payload: Dict[str, Any]) -> httpx.Response:
    return httpx.Response(200, json=payload)


def _sse_response(events: List[Dict[str, Any]]) -> httpx.Response:
    return httpx.Response(
        200,
        headers={"content-type": "text/event-stream"},
        content=_sse_body(events),
    )


class _ParsedAnswer(pydantic.BaseModel):
    answer: str


@pytest.mark.parametrize(
    "usage",
    [
        None,
        {
            "input_tokens": 15,
            "input_tokens_details": {"cached_tokens": 0},
            "output_tokens": 8,
            "output_tokens_details": {"reasoning_tokens": 0},
            "total_tokens": 23,
        },
    ],
    ids=["no_usage_official_shape", "with_usage"],
)
def test_sync_responses_create_stream__response_failed__logs_error_info(
    fake_backend: Any, usage: Optional[Dict[str, Any]]
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Backend failed mid-stream"},
        usage=usage,
        output=[],
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    stream = client.responses.create(model="gpt-4.1", input="Hello", stream=True)
    received = list(stream)
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]

    expected = {
        "exception_type": "ResponseError",
        "message": "server_error: Backend failed mid-stream",
        "traceback": "server_error: Backend failed mid-stream",
    }
    assert span.error_info == expected
    assert trace.error_info == expected
    assert span.metadata["status"] == "failed"


@pytest.mark.asyncio
async def test_async_responses_create_stream__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_is_overloaded", "message": "Service overloaded"},
        usage=None,
        output=[],
    )
    client = _make_async_client(lambda request: _sse_response(events))

    stream = await client.responses.create(model="gpt-4.1", input="Hello", stream=True)
    received = [event async for event in stream]
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]

    expected = {
        "exception_type": "ResponseError",
        "message": "server_is_overloaded: Service overloaded",
        "traceback": "server_is_overloaded: Service overloaded",
    }
    assert span.error_info == expected
    assert trace.error_info == expected


def test_sync_responses_stream_manager__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Stream manager failure"},
        usage=None,
        output=[],
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    with client.responses.stream(model="gpt-4.1", input="Hello") as stream:
        received = list(stream)
        assert received[-1].type == "response.failed"
        with pytest.raises(RuntimeError):
            stream.get_final_response()

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]

    expected = {
        "exception_type": "ResponseError",
        "message": "server_error: Stream manager failure",
        "traceback": "server_error: Stream manager failure",
    }
    assert span.error_info == expected
    assert trace.error_info == expected


@pytest.mark.asyncio
async def test_async_responses_stream_manager__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Async stream manager failure"},
        usage=None,
        output=[],
    )
    client = _make_async_client(lambda request: _sse_response(events))

    async with client.responses.stream(model="gpt-4.1", input="Hello") as stream:
        received = [event async for event in stream]
        assert received[-1].type == "response.failed"
        with pytest.raises(RuntimeError):
            await stream.get_final_response()

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]

    expected = {
        "exception_type": "ResponseError",
        "message": "server_error: Async stream manager failure",
        "traceback": "server_error: Async stream manager failure",
    }
    assert span.error_info == expected
    assert trace.error_info == expected


def test_sync_responses_create_parse_and_raw__failed_response__logs_error_info(
    fake_backend: Any,
) -> None:
    payload = _base_response_payload(
        status="failed",
        error={"code": "model_error", "message": "Model execution failed"},
    )
    client = _make_sync_client(lambda request: _json_response(payload))

    client.responses.create(model="gpt-4.1", input="Hello")
    client.responses.parse(model="gpt-4.1", input="Hello", text_format=_ParsedAnswer)
    raw = client.responses.with_raw_response.create(model="gpt-4.1", input="Hello")
    assert raw.parse().status == "failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 3

    expected = {
        "exception_type": "ResponseError",
        "message": "model_error: Model execution failed",
        "traceback": "model_error: Model execution failed",
    }
    for trace in fake_backend.trace_trees:
        assert trace.error_info == expected
        assert trace.spans[0].error_info == expected


def test_sync_responses_with_raw_response_stream__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Raw stream failure"},
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    raw = client.responses.with_raw_response.create(
        model="gpt-4.1", input="Hello", stream=True
    )
    received = list(raw.parse())
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]
    expected = {
        "exception_type": "ResponseError",
        "message": "server_error: Raw stream failure",
        "traceback": "server_error: Raw stream failure",
    }
    assert span.error_info == expected
    assert trace.error_info == expected


@pytest.mark.asyncio
async def test_async_responses_create_parse_and_raw_stream__failed_response__logs_error_info(
    fake_backend: Any,
) -> None:
    payload = _base_response_payload(
        status="failed",
        error={"code": "model_error", "message": "Async model failure"},
    )
    client = _make_async_client(lambda request: _json_response(payload))

    await client.responses.create(model="gpt-4.1", input="Hello")
    await client.responses.parse(
        model="gpt-4.1", input="Hello", text_format=_ParsedAnswer
    )
    raw = await client.responses.with_raw_response.create(
        model="gpt-4.1", input="Hello"
    )
    assert raw.parse().status == "failed"

    events = _failed_sse_events(
        error={"code": "model_error", "message": "Async raw stream failure"},
    )
    stream_client = _make_async_client(lambda request: _sse_response(events))
    raw_stream = await stream_client.responses.with_raw_response.create(
        model="gpt-4.1", input="Hello", stream=True
    )
    received = [event async for event in raw_stream.parse()]
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 4
    for trace in fake_backend.trace_trees[:3]:
        assert trace.spans[0].error_info == {
            "exception_type": "ResponseError",
            "message": "model_error: Async model failure",
            "traceback": "model_error: Async model failure",
        }
    assert fake_backend.trace_trees[3].spans[0].error_info == {
        "exception_type": "ResponseError",
        "message": "model_error: Async raw stream failure",
        "traceback": "model_error: Async raw stream failure",
    }


def test_failed_response_nested_under_tracked_parent__only_child_span_marked(
    fake_backend: Any,
) -> None:
    payload = _base_response_payload(
        status="failed",
        error={"code": "server_error", "message": "Subcall failed"},
    )
    client = _make_sync_client(lambda request: _json_response(payload))

    @opik.track
    def parent_workflow() -> str:
        resp = client.responses.create(model="gpt-4.1", input="Hello")
        return f"handled:{resp.status}"

    assert parent_workflow() == "handled:failed"

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    parent_span = trace.spans[0]
    llm_span = parent_span.spans[0]

    assert trace.error_info is None
    assert parent_span.error_info is None
    assert llm_span.error_info == {
        "exception_type": "ResponseError",
        "message": "server_error: Subcall failed",
        "traceback": "server_error: Subcall failed",
    }


@pytest.mark.parametrize(
    ("status", "error", "incomplete_details"),
    [
        ("completed", None, None),
        ("incomplete", None, {"reason": "max_output_tokens"}),
        ("queued", None, None),
        ("in_progress", None, None),
        ("cancelled", None, None),
        ("completed", {"code": "server_error", "message": "stale error"}, None),
    ],
    ids=[
        "completed",
        "incomplete_max_output_tokens",
        "queued",
        "in_progress",
        "cancelled",
        "non_failed_with_error",
    ],
)
def test_non_failed_statuses__do_not_set_error_info(
    fake_backend: Any,
    status: str,
    error: Optional[Dict[str, Any]],
    incomplete_details: Optional[Dict[str, Any]],
) -> None:
    payload = _base_response_payload(
        status=status,
        error=error,
        incomplete_details=incomplete_details,
    )
    client = _make_sync_client(lambda request: _json_response(payload))
    client.responses.create(model="gpt-4.1", input="Hello")

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    assert trace.error_info is None
    assert trace.spans[0].error_info is None


_OMIT_ERROR_KEY = object()


@pytest.mark.parametrize(
    ("error_payload", "expected_message"),
    [
        pytest.param(
            {"code": "server_error", "message": "Boom"},
            "server_error: Boom",
            id="code_and_message",
        ),
        pytest.param(
            {"code": "server_error", "message": "server_error"},
            "server_error",
            id="code_equals_message",
        ),
        pytest.param(
            {"code": "server_error"},
            "server_error",
            id="code_only",
        ),
        pytest.param(
            {"code": "server_error", "message": "   "},
            "server_error",
            id="code_and_whitespace_message",
        ),
        pytest.param(
            {"code": "   ", "message": "Only message"},
            "Only message",
            id="message_only",
        ),
        pytest.param(
            None,
            "OpenAI response failed",
            id="none_error",
        ),
        pytest.param(
            _OMIT_ERROR_KEY,
            "OpenAI response failed",
            id="missing_error_key",
        ),
        pytest.param(
            {},
            "OpenAI response failed",
            id="empty_dict_error",
        ),
        pytest.param(
            {"code": 500, "message": ["bad"]},
            "OpenAI response failed",
            id="non_string_error_fields",
        ),
        pytest.param(
            "non-dict-error",
            "OpenAI response failed",
            id="non_dict_error",
        ),
    ],
)
def test_sync_responses_create__failed_response_error_payload_edge_cases__logs_error_info(
    fake_backend: Any,
    error_payload: Any,
    expected_message: str,
) -> None:
    payload = _base_response_payload(status="failed", error=None, usage=None, output=[])
    if error_payload is _OMIT_ERROR_KEY:
        payload.pop("error", None)
    else:
        payload["error"] = error_payload

    client = _make_sync_client(lambda request: httpx.Response(200, json=payload))
    response = client.responses.create(model="gpt-4.1", input="Hello")
    assert response.status == "failed"

    opik.flush_tracker()
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]

    expected = {
        "exception_type": "ResponseError",
        "message": expected_message,
        "traceback": expected_message,
    }
    assert span.error_info == expected
    assert trace.error_info == expected
