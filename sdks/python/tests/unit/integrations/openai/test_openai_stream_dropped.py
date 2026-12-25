"""Unit tests for ending ``track_openai`` stream spans when a stream is dropped.

A stream returned by ``chat.completions.create(stream=True)`` may be dropped
without being read, or after being read only with ``next()``. These tests run
offline against ``httpx.MockTransport`` and capture spans with ``fake_backend``.
"""

import asyncio
import gc
import json
import threading
import weakref
from typing import Any, Optional

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

from .... import testlib

MODEL = "gpt-4o-mini"
WORDS = ["one ", "two ", "three"]


def _chunk(content: str, finish_reason: Optional[str] = None) -> dict:
    return {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": MODEL,
        "choices": [
            {
                "index": 0,
                "delta": {"role": "assistant", "content": content},
                "finish_reason": finish_reason,
            }
        ],
    }


def _handler(request: httpx.Request) -> httpx.Response:
    events = [_chunk(word) for word in WORDS[:-1]] + [_chunk(WORDS[-1], "stop")]
    body = b"".join(
        [f"data: {json.dumps(event)}\n\n".encode() for event in events]
        + [b"data: [DONE]\n\n"]
    )
    return httpx.Response(
        200, content=body, headers={"content-type": "text/event-stream"}
    )


def _sync_client() -> Any:
    return track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
        )
    )


def _async_client() -> Any:
    return track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(_handler)),
        )
    )


def _create_kwargs() -> dict:
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_trace(fake_backend: Any, content: Optional[str]) -> None:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    expected_output = (
        None
        if content is None
        else {
            "choices": [
                {
                    "index": 0,
                    "message": {"role": "assistant", "content": content},
                }
            ]
        }
    )
    expected_input = testlib.ANY_DICT.containing(
        {"messages": [{"role": "user", "content": "hi"}]}
    )
    testlib.assert_equal(
        testlib.TraceModel(
            id=testlib.ANY_BUT_NONE,
            name="chat_completion_stream",
            input=expected_input,
            output=expected_output,
            tags=["openai"],
            metadata=testlib.ANY_DICT,
            start_time=testlib.ANY_BUT_NONE,
            end_time=testlib.ANY_BUT_NONE,
            last_updated_at=testlib.ANY_BUT_NONE,
            spans=[
                testlib.SpanModel(
                    id=testlib.ANY_BUT_NONE,
                    type="llm",
                    name="chat_completion_stream",
                    input=expected_input,
                    output=expected_output,
                    tags=["openai"],
                    metadata=testlib.ANY_DICT,
                    usage=testlib.ANY,
                    start_time=testlib.ANY_BUT_NONE,
                    end_time=testlib.ANY_BUT_NONE,
                    spans=[],
                    model=MODEL,
                    provider="openai",
                )
            ],
        ),
        fake_backend.trace_trees[0],
    )
    tree = fake_backend.trace_trees[0]
    assert tree.end_time is not None
    assert tree.spans[0].end_time is not None


def _span_ended(fake_backend: Any) -> bool:
    opik.flush_tracker()
    trees = fake_backend.trace_trees
    return (
        len(trees) == 1
        and trees[0].end_time is not None
        and trees[0].spans[0].end_time is not None
    )


def test_openai_stream__created_and_dropped_unread__ends_span_without_gc(
    fake_backend,
):
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**_create_kwargs())
        stream_ref = weakref.ref(stream)
        del stream

        assert stream_ref() is None
        _assert_trace(fake_backend, None)
    finally:
        gc.enable()


def test_openai_stream__read_with_next_then_dropped__freed_and_ended_without_gc(
    fake_backend,
):
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**_create_kwargs())
        assert next(stream).choices[0].delta.content == "one "
        stream_ref = weakref.ref(stream)
        del stream

        assert stream_ref() is None
        _assert_trace(fake_backend, "one ")
    finally:
        gc.enable()


def test_openai_stream__created_and_closed_unread__ends_span(fake_backend):
    stream = _sync_client().chat.completions.create(**_create_kwargs())
    stream.close()

    _assert_trace(fake_backend, None)


def test_openai_stream__fully_read_then_dropped__ends_span_once(fake_backend):
    stream = _sync_client().chat.completions.create(**_create_kwargs())
    read = [chunk.choices[0].delta.content for chunk in stream]
    stream.close()
    del stream
    gc.collect()

    assert "".join(read) == "".join(WORDS)
    assert _span_ended(fake_backend)


async def _drop_async_stream(read_one: bool) -> None:
    stream = await _async_client().chat.completions.create(**_create_kwargs())
    if read_one:
        await stream.__anext__()
    del stream


# ``openai.AsyncStream`` keeps its own async generator, which refers back to the
# stream, so an async stream is released by cyclic GC rather than by refcounting.
# The span must still end once that happens, including when it was never read.


@pytest.mark.asyncio
async def test_openai_async_stream__created_and_dropped_unread__ends_span(
    fake_backend,
):
    await _drop_async_stream(read_one=False)
    gc.collect()

    _assert_trace(fake_backend, None)


@pytest.mark.asyncio
async def test_openai_async_stream__read_with_anext_then_dropped__ends_span(
    fake_backend,
):
    await _drop_async_stream(read_one=True)
    gc.collect()

    _assert_trace(fake_backend, "one ")


@pytest.mark.asyncio
async def test_openai_async_stream__created_and_closed_unread__ends_span(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())
    await stream.close()

    _assert_trace(fake_backend, None)


class _BlockingStream(httpx.SyncByteStream):
    # After the first event, waits until the response is closed, then fails.
    def __init__(self):
        self.waiting = threading.Event()
        self.closed = threading.Event()

    def __iter__(self):
        yield f"data: {json.dumps(_chunk(WORDS[0]))}\n\n".encode()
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
        yield f"data: {json.dumps(_chunk(WORDS[0]))}\n\n".encode()
        self.waiting.set()
        await asyncio.wait_for(self.closed.wait(), 5)
        raise httpx.ReadError("response closed")

    async def aclose(self):
        self.closed.set()


def _blocking_handler(byte_stream: Any):
    return lambda request: httpx.Response(
        200, stream=byte_stream, headers={"content-type": "text/event-stream"}
    )


def _assert_ended_with_error(fake_backend: Any) -> None:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    tree = fake_backend.trace_trees[0]
    assert tree.end_time is not None
    assert tree.spans[0].end_time is not None
    assert tree.error_info is not None
    assert tree.spans[0].error_info is not None


def test_openai_stream__closed_while_for_loop_read_blocked__span_ended_with_error(
    fake_backend,
):
    # A plain for loop reads through its own generator, which is not stored on
    # the stream. close() from another thread must leave the span to that
    # generator, so the error raised by the blocked read is recorded.
    byte_stream = _BlockingStream()
    client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(
                transport=httpx.MockTransport(_blocking_handler(byte_stream))
            ),
        )
    )
    stream = client.chat.completions.create(**_create_kwargs())
    errors = []

    def read_loop():
        try:
            for _ in stream:
                pass
        except Exception as exception:
            errors.append(exception)

    reader = threading.Thread(target=read_loop)
    reader.start()
    assert byte_stream.waiting.wait(5)

    stream.close()
    reader.join(5)

    assert len(errors) == 1
    _assert_ended_with_error(fake_backend)


@pytest.mark.asyncio
async def test_openai_async_stream__closed_while_async_for_read_blocked__span_ended_with_error(
    fake_backend,
):
    byte_stream = _AsyncBlockingStream()
    client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(
                transport=httpx.MockTransport(_blocking_handler(byte_stream))
            ),
        )
    )
    stream = await client.chat.completions.create(**_create_kwargs())
    errors = []

    async def read_loop():
        try:
            async for _ in stream:
                pass
        except Exception as exception:
            errors.append(exception)

    reader = asyncio.create_task(read_loop())
    await asyncio.wait_for(byte_stream.waiting.wait(), 5)

    await stream.close()
    await reader

    assert len(errors) == 1
    _assert_ended_with_error(fake_backend)
