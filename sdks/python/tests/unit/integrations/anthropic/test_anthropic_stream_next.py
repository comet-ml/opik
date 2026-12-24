import asyncio
import gc
import json
import threading

import anthropic
import pytest

import opik
from opik.integrations.anthropic import track_anthropic
from ....testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
)

try:
    import httpx2 as httpx
except ImportError:
    import httpx


MODEL = "claude-x"
TEXT = "Hello world"
EVENTS = [
    {
        "type": "message_start",
        "message": {
            "id": "m1",
            "type": "message",
            "role": "assistant",
            "model": MODEL,
            "content": [],
            "stop_reason": None,
            "stop_sequence": None,
            "usage": {"input_tokens": 3, "output_tokens": 0},
        },
    },
    {
        "type": "content_block_start",
        "index": 0,
        "content_block": {"type": "text", "text": ""},
    },
    {
        "type": "content_block_delta",
        "index": 0,
        "delta": {"type": "text_delta", "text": TEXT},
    },
    {"type": "content_block_stop", "index": 0},
    {
        "type": "message_delta",
        "delta": {"stop_reason": "end_turn", "stop_sequence": None},
        "usage": {"output_tokens": 2},
    },
    {"type": "message_stop"},
]
READS = [
    ("next", TEXT),
    ("next_then_loop", TEXT),
    ("next_then_close", ""),
    ("loop", TEXT),
]
INVALID_TOOL_JSON_EVENTS = [
    {
        "type": "message_start",
        "message": {
            "id": "m1",
            "type": "message",
            "role": "assistant",
            "model": MODEL,
            "content": [],
            "stop_reason": None,
            "stop_sequence": None,
            "usage": {"input_tokens": 3, "output_tokens": 0},
        },
    },
    {
        "type": "content_block_start",
        "index": 0,
        "content_block": {
            "type": "tool_use",
            "id": "toolu_1",
            "name": "get_weather",
            "input": {},
        },
    },
    {
        "type": "content_block_delta",
        "index": 0,
        "delta": {"type": "input_json_delta", "partial_json": "{not json"},
    },
    {"type": "content_block_stop", "index": 0},
    {
        "type": "message_delta",
        "delta": {"stop_reason": "tool_use", "stop_sequence": None},
        "usage": {"output_tokens": 2},
    },
    {"type": "message_stop"},
]


def _sse(events=EVENTS):
    return "".join(
        f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events
    ).encode()


class _FailingStream(httpx.SyncByteStream):
    def __iter__(self):
        yield _sse(EVENTS[:1])
        raise httpx.ReadError("connection dropped")


class _AsyncFailingStream(httpx.AsyncByteStream):
    async def __aiter__(self):
        yield _sse(EVENTS[:1])
        raise httpx.ReadError("connection dropped")


class _BlockingStream(httpx.SyncByteStream):
    def __init__(self):
        self.waiting = threading.Event()
        self.closed = threading.Event()

    def __iter__(self):
        yield _sse(EVENTS[:1])
        self.waiting.set()
        self.closed.wait(5)
        raise httpx.ReadError("response closed")

    def close(self):
        self.closed.set()


class _AsyncBlockingStream(httpx.AsyncByteStream):
    def __init__(self):
        self.waiting = asyncio.Event()
        self.closed = asyncio.Event()

    async def __aiter__(self):
        yield _sse(EVENTS[:1])
        self.waiting.set()
        await asyncio.wait_for(self.closed.wait(), 5)
        raise httpx.ReadError("response closed")

    async def aclose(self):
        self.closed.set()


def _handler(request):
    return httpx.Response(
        200,
        content=_sse(),
        headers={"content-type": "text/event-stream"},
    )


def _stream_handler(byte_stream):
    return lambda request: httpx.Response(
        200, stream=byte_stream, headers={"content-type": "text/event-stream"}
    )


def _sync_client(handler=_handler):
    return track_anthropic(
        anthropic.Anthropic(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )


def _async_client(handler=_handler):
    return track_anthropic(
        anthropic.AsyncAnthropic(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
        )
    )


def _create_kwargs():
    return dict(
        model=MODEL,
        max_tokens=10,
        messages=[{"role": "user", "content": "hi"}],
        stream=True,
    )


def _event_text(event):
    delta = getattr(event, "delta", None)
    return getattr(delta, "text", None) or ""


def _output_text(output):
    if not output:
        return ""
    return "".join(
        block.get("text", "")
        for block in output.get("content") or []
        if block.get("type") == "text"
    )


def _assert_trace(fake_backend, content, error_info=None):
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]
    assert trace.name == "anthropic_messages_create"
    assert span.name == "anthropic_messages_create"
    assert trace.end_time is not None
    assert span.end_time is not None
    assert trace.input == ANY_DICT.containing(
        {"messages": [{"role": "user", "content": "hi"}]}
    )
    if error_info is not None:
        assert span.error_info is not None
        assert span.output is None
        return
    assert span.error_info is None
    assert span.output is not None
    assert _output_text(span.output) == content


def _read(stream, how):
    if how == "loop":
        return [_event_text(event) for event in stream]
    if how == "next":
        read = []
        while True:
            try:
                read.append(_event_text(next(stream)))
            except StopIteration:
                return read
    first = _event_text(next(stream))
    if how == "next_then_close":
        stream.close()
        return [first]
    return [first] + [_event_text(event) for event in stream]


async def _aread(stream, how):
    if how == "loop":
        return [_event_text(event) async for event in stream]
    if how == "next":
        read = []
        while True:
            try:
                read.append(_event_text(await stream.__anext__()))
            except StopAsyncIteration:
                return read
    first = _event_text(await stream.__anext__())
    if how == "next_then_close":
        await stream.close()
        return [first]
    return [first] + [_event_text(event) async for event in stream]


@pytest.mark.parametrize("how, expected", READS)
def test_anthropic_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().messages.create(**_create_kwargs())

    read = _read(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize("how, expected", READS)
async def test_anthropic_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().messages.create(**_create_kwargs())

    read = await _aread(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


def test_anthropic_stream__fails_while_read_with_next__span_ended_with_error(
    fake_backend,
):
    client = _sync_client(_stream_handler(_FailingStream()))
    stream = client.messages.create(**_create_kwargs())

    next(stream)
    with pytest.raises(anthropic.APIConnectionError):
        next(stream)

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_anthropic_async_stream__fails_while_read_with_anext__span_ended_with_error(
    fake_backend,
):
    client = _async_client(_stream_handler(_AsyncFailingStream()))
    stream = await client.messages.create(**_create_kwargs())

    await stream.__anext__()
    with pytest.raises(anthropic.APIConnectionError):
        await stream.__anext__()

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


def test_anthropic_stream__closed_while_next_runs_in_a_thread__close_does_not_raise(
    fake_backend,
):
    byte_stream = _BlockingStream()
    stream = _sync_client(_stream_handler(byte_stream)).messages.create(
        **_create_kwargs()
    )
    next(stream)
    errors = []

    def read_on():
        try:
            next(stream)
        except Exception as exception:
            errors.append(exception)

    reader = threading.Thread(target=read_on)
    reader.start()
    assert byte_stream.waiting.wait(5)

    stream.close()
    reader.join(5)

    assert [type(e) for e in errors] == [anthropic.APIConnectionError]
    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_anthropic_async_stream__closed_while_anext_runs_in_a_task__close_does_not_raise(
    fake_backend,
):
    byte_stream = _AsyncBlockingStream()
    client = _async_client(_stream_handler(byte_stream))
    stream = await client.messages.create(**_create_kwargs())
    await stream.__anext__()

    reader = asyncio.create_task(stream.__anext__())
    await asyncio.wait_for(byte_stream.waiting.wait(), 5)

    await stream.close()
    with pytest.raises(anthropic.APIConnectionError):
        await reader

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


def test_untracked_anthropic_stream__read_with_next__still_works(fake_backend):
    _sync_client().messages.create(**_create_kwargs()).close()
    untracked = anthropic.Anthropic(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
    )
    stream = untracked.messages.create(**_create_kwargs())

    assert next(stream).type == "message_start"
    assert [event.type for event in stream] == [
        "content_block_start",
        "content_block_delta",
        "content_block_stop",
        "message_delta",
        "message_stop",
    ]


def test_anthropic_stream__invalid_tool_json_while_read_with_next__span_ended_without_raising(
    fake_backend,
):
    """A tool call that streams invalid JSON must not leak out of next() or
    leave the span open. Aggregation fails, the span still ends with no output.
    """

    def handler(request):
        return httpx.Response(
            200,
            content=_sse(INVALID_TOOL_JSON_EVENTS),
            headers={"content-type": "text/event-stream"},
        )

    stream = _sync_client(handler).messages.create(**_create_kwargs())

    types = []
    while True:
        try:
            types.append(next(stream).type)
        except StopIteration:
            break

    assert types == [
        "message_start",
        "content_block_start",
        "content_block_delta",
        "content_block_stop",
        "message_delta",
        "message_stop",
    ]

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    span = trace.spans[0]
    assert trace.end_time is not None
    assert span.end_time is not None
    assert span.error_info is None
    assert span.output is None


def test_anthropic_stream__loop_mutates_delta_text__span_keeps_original_text(
    fake_backend,
):
    stream = _sync_client().messages.create(**_create_kwargs())

    mutated = False
    for event in stream:
        if _event_text(event):
            event.delta.text = "MUTATED"
            mutated = True

    assert mutated
    _assert_trace(fake_backend, TEXT)


@pytest.mark.asyncio
async def test_anthropic_async_stream__loop_mutates_delta_text__span_keeps_original_text(
    fake_backend,
):
    stream = await _async_client().messages.create(**_create_kwargs())

    mutated = False
    async for event in stream:
        if _event_text(event):
            event.delta.text = "MUTATED"
            mutated = True

    assert mutated
    _assert_trace(fake_backend, TEXT)


def test_anthropic_stream__loop_broken_early__span_ended_without_gc(fake_backend):
    gc.disable()
    try:
        stream = _sync_client().messages.create(**_create_kwargs())
        for _event in stream:
            break
        _assert_trace(fake_backend, "")
    finally:
        gc.enable()
