"""Offline regression tests for OpenAI Responses API failed responses (`error_info`)."""

from __future__ import annotations

import json
from typing import Any, Callable, Dict, List, Optional

import httpx
import openai
import pydantic
import pytest

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.openai import track_openai

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)
from .constants import EXPECTED_OPENAI_USAGE_LOGGED_FORMAT, MODEL_FOR_TESTS

MockHandler = Callable[[httpx.Request], httpx.Response]


def _base_response_payload(
    *,
    status: str = "failed",
    error: Optional[Dict[str, Any]] = None,
    usage: Optional[Dict[str, Any]] = None,
    output: Optional[List[Dict[str, Any]]] = None,
    incomplete_details: Optional[Dict[str, Any]] = None,
    response_id: str = "resp_test_1",
    model: str = MODEL_FOR_TESTS,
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


def _make_sync_client(handler: MockHandler) -> openai.OpenAI:
    http_client = httpx.Client(transport=httpx.MockTransport(handler))
    return track_openai(openai.OpenAI(api_key="test-key", http_client=http_client))


def _make_async_client(handler: MockHandler) -> openai.AsyncOpenAI:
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


def _expected_error_info(message: str) -> Dict[str, str]:
    return {
        "exception_type": "ResponseError",
        "message": message,
        "traceback": message,
    }


def _expected_responses_span(
    *,
    name: str = "responses_create",
    expected_input: Optional[Dict[str, Any]] = None,
    error_info: Optional[Dict[str, Any]] = None,
    usage: Optional[Dict[str, Any]] = None,
) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        type="llm",
        name=name,
        input={"input": "Hello"} if expected_input is None else expected_input,
        output=ANY_DICT,
        tags=["openai"],
        metadata=ANY_DICT,
        usage=usage,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[],
        model=MODEL_FOR_TESTS,
        provider="openai",
        error_info=error_info,
        source="sdk",
    )


def _expected_responses_trace_tree(
    *,
    name: str = "responses_create",
    expected_input: Optional[Dict[str, Any]] = None,
    error_info: Optional[Dict[str, Any]] = None,
    usage: Optional[Dict[str, Any]] = None,
) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input={"input": "Hello"} if expected_input is None else expected_input,
        output=ANY_DICT,
        tags=["openai"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            _expected_responses_span(
                name=name,
                expected_input=expected_input,
                error_info=error_info,
                usage=usage,
            )
        ],
        error_info=error_info,
        source="sdk",
    )


class _ParsedAnswer(pydantic.BaseModel):
    answer: str


@pytest.mark.parametrize(
    ("usage", "expected_usage"),
    [
        (None, None),
        (
            {
                "input_tokens": 15,
                "input_tokens_details": {"cached_tokens": 0},
                "output_tokens": 8,
                "output_tokens_details": {"reasoning_tokens": 0},
                "total_tokens": 23,
            },
            EXPECTED_OPENAI_USAGE_LOGGED_FORMAT,
        ),
    ],
    ids=["no_usage_official_shape", "with_usage"],
)
def test_sync_responses_create_stream__response_failed__logs_error_info(
    fake_backend: Any,
    usage: Optional[Dict[str, Any]],
    expected_usage: Optional[Dict[str, Any]],
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Backend failed mid-stream"},
        usage=usage,
        output=[],
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    stream = client.responses.create(model=MODEL_FOR_TESTS, input="Hello", stream=True)
    received = list(stream)
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info("server_error: Backend failed mid-stream"),
            usage=expected_usage,
        ),
        fake_backend.trace_trees[0],
    )
    assert fake_backend.trace_trees[0].spans[0].metadata["status"] == "failed"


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

    stream = await client.responses.create(
        model=MODEL_FOR_TESTS, input="Hello", stream=True
    )
    received = [event async for event in stream]
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info("server_is_overloaded: Service overloaded"),
        ),
        fake_backend.trace_trees[0],
    )


def test_sync_responses_stream_manager__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Stream manager failure"},
        usage=None,
        output=[],
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    with client.responses.stream(model=MODEL_FOR_TESTS, input="Hello") as stream:
        received = list(stream)
        assert received[-1].type == "response.failed"
        with pytest.raises(RuntimeError):
            stream.get_final_response()

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info("server_error: Stream manager failure"),
        ),
        fake_backend.trace_trees[0],
    )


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

    async with client.responses.stream(model=MODEL_FOR_TESTS, input="Hello") as stream:
        received = [event async for event in stream]
        assert received[-1].type == "response.failed"
        with pytest.raises(RuntimeError):
            await stream.get_final_response()

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info(
                "server_error: Async stream manager failure"
            ),
        ),
        fake_backend.trace_trees[0],
    )


def test_sync_responses_create_parse_and_raw__failed_response__logs_error_info(
    fake_backend: Any,
) -> None:
    payload = _base_response_payload(
        status="failed",
        error={"code": "model_error", "message": "Model execution failed"},
    )
    client = _make_sync_client(lambda request: _json_response(payload))

    client.responses.create(model=MODEL_FOR_TESTS, input="Hello")
    client.responses.parse(
        model=MODEL_FOR_TESTS, input="Hello", text_format=_ParsedAnswer
    )
    raw = client.responses.with_raw_response.create(
        model=MODEL_FOR_TESTS, input="Hello"
    )
    assert raw.parse().status == "failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 3

    expected_error = _expected_error_info("model_error: Model execution failed")
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_create", error_info=expected_error
        ),
        fake_backend.trace_trees[0],
    )
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_parse",
            expected_input=ANY_DICT,
            error_info=expected_error,
        ),
        fake_backend.trace_trees[1],
    )
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_create", error_info=expected_error
        ),
        fake_backend.trace_trees[2],
    )


def test_sync_responses_with_raw_response_stream__response_failed__logs_error_info(
    fake_backend: Any,
) -> None:
    events = _failed_sse_events(
        error={"code": "server_error", "message": "Raw stream failure"},
    )
    client = _make_sync_client(lambda request: _sse_response(events))

    raw = client.responses.with_raw_response.create(
        model=MODEL_FOR_TESTS, input="Hello", stream=True
    )
    received = list(raw.parse())
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info("server_error: Raw stream failure"),
        ),
        fake_backend.trace_trees[0],
    )


@pytest.mark.asyncio
async def test_async_responses_create_parse_and_raw_stream__failed_response__logs_error_info(
    fake_backend: Any,
) -> None:
    payload = _base_response_payload(
        status="failed",
        error={"code": "model_error", "message": "Async model failure"},
    )
    client = _make_async_client(lambda request: _json_response(payload))

    await client.responses.create(model=MODEL_FOR_TESTS, input="Hello")
    await client.responses.parse(
        model=MODEL_FOR_TESTS, input="Hello", text_format=_ParsedAnswer
    )
    raw = await client.responses.with_raw_response.create(
        model=MODEL_FOR_TESTS, input="Hello"
    )
    assert raw.parse().status == "failed"

    events = _failed_sse_events(
        error={"code": "model_error", "message": "Async raw stream failure"},
    )
    stream_client = _make_async_client(lambda request: _sse_response(events))
    raw_stream = await stream_client.responses.with_raw_response.create(
        model=MODEL_FOR_TESTS, input="Hello", stream=True
    )
    received = [event async for event in raw_stream.parse()]
    assert received[-1].type == "response.failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 4
    expected_non_stream_error = _expected_error_info("model_error: Async model failure")
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_create", error_info=expected_non_stream_error
        ),
        fake_backend.trace_trees[0],
    )
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_parse",
            expected_input=ANY_DICT,
            error_info=expected_non_stream_error,
        ),
        fake_backend.trace_trees[1],
    )
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_create", error_info=expected_non_stream_error
        ),
        fake_backend.trace_trees[2],
    )
    assert_equal(
        _expected_responses_trace_tree(
            name="responses_create",
            error_info=_expected_error_info("model_error: Async raw stream failure"),
        ),
        fake_backend.trace_trees[3],
    )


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
        resp = client.responses.create(model=MODEL_FOR_TESTS, input="Hello")
        return f"handled:{resp.status}"

    assert parent_workflow() == "handled:failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    expected_nested_trace = TraceModel(
        id=ANY_BUT_NONE,
        name="parent_workflow",
        input={},
        output={"output": "handled:failed"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        error_info=None,
        source="sdk",
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="parent_workflow",
                input={},
                output={"output": "handled:failed"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                error_info=None,
                source="sdk",
                spans=[
                    _expected_responses_span(
                        error_info=_expected_error_info("server_error: Subcall failed"),
                    )
                ],
            )
        ],
    )
    assert_equal(expected_nested_trace, fake_backend.trace_trees[0])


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
    client.responses.create(model=MODEL_FOR_TESTS, input="Hello")

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(error_info=None),
        fake_backend.trace_trees[0],
    )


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
    response = client.responses.create(model=MODEL_FOR_TESTS, input="Hello")
    assert response.status == "failed"

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_responses_trace_tree(
            error_info=_expected_error_info(expected_message),
        ),
        fake_backend.trace_trees[0],
    )
