"""Unit tests for ending ``track_openai`` stream spans when a stream is dropped.

A stream returned by ``chat.completions.create(stream=True)`` may be dropped
without being read, or after being read only with ``next()``. These tests run
offline against ``httpx.MockTransport`` and capture spans with ``fake_backend``.
"""

import gc
import json
import weakref
from typing import Any, Optional

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

from ....testlib import (
    ANY,
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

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
    expected_input = ANY_DICT.containing(
        {"messages": [{"role": "user", "content": "hi"}]}
    )
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat_completion_stream",
            input=expected_input,
            output=expected_output,
            tags=["openai"],
            metadata=ANY_DICT,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="chat_completion_stream",
                    input=expected_input,
                    output=expected_output,
                    tags=["openai"],
                    metadata=ANY_DICT,
                    usage=ANY,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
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
