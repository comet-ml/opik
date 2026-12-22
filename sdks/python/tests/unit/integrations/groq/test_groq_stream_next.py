import gc
import json

import groq
import httpx
import pytest

import opik
from opik.integrations.groq import track_groq
from ....testlib import (
    ANY,
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

MODEL = "llama-3.1-8b-instant"
WORDS = ["one ", "two ", "three"]
READS = [
    ("next", "one two three"),
    ("next_then_loop", "one two three"),
    ("next_then_close", "one "),
]


def _chunk(content, finish_reason=None):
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


def _sse_events():
    events = [_chunk(w) for w in WORDS[:-1]] + [_chunk(WORDS[-1], "stop")]
    return [f"data: {json.dumps(e)}\n\n".encode() for e in events] + [
        b"data: [DONE]\n\n"
    ]


def _handler(request):
    return httpx.Response(
        200,
        content=b"".join(_sse_events()),
        headers={"content-type": "text/event-stream"},
    )


def _sync_client(handler=_handler):
    return track_groq(
        groq.Groq(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )


def _async_client(handler=_handler):
    return track_groq(
        groq.AsyncGroq(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
        )
    )


def _create_kwargs():
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_trace(fake_backend, content):
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    expected_output = {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": content},
                **({"finish_reason": "stop"} if content == "".join(WORDS) else {}),
            }
        ]
    }
    expected_input = ANY_DICT.containing(
        {"messages": [{"role": "user", "content": "hi"}]}
    )
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat_completion_stream",
            input=expected_input,
            output=expected_output,
            tags=["groq"],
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
                    tags=["groq"],
                    metadata=ANY_DICT,
                    usage=ANY,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    model=MODEL,
                    provider="groq",
                )
            ],
        ),
        fake_backend.trace_trees[0],
    )


def _read(stream, how):
    if how == "next":
        return [
            c.choices[0].delta.content for c in iter(lambda: next(stream, None), None)
        ]
    first = next(stream).choices[0].delta.content
    if how == "next_then_close":
        stream.close()
        return [first]
    return [first] + [c.choices[0].delta.content for c in stream]


async def _aread(stream, how):
    if how == "next":
        read = []
        while True:
            try:
                read.append((await stream.__anext__()).choices[0].delta.content)
            except StopAsyncIteration:
                return read
    first = (await stream.__anext__()).choices[0].delta.content
    if how == "next_then_close":
        await stream.close()
        return [first]
    return [first] + [c.choices[0].delta.content async for c in stream]


@pytest.mark.parametrize("how, expected", READS)
def test_groq_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().chat.completions.create(**_create_kwargs())

    read = _read(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize("how, expected", READS)
async def test_groq_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())

    read = await _aread(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


def test_untracked_groq_stream__read_with_next__still_works(fake_backend):
    # A tracked call first, because the patch is installed on the groq classes.
    _sync_client().chat.completions.create(**_create_kwargs()).close()
    untracked = groq.Groq(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
    )
    stream = untracked.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    assert [c.choices[0].delta.content for c in stream] == ["two ", "three"]


def test_groq_stream__loop_broken_early__span_ended_without_gc(fake_backend):
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**_create_kwargs())
        for chunk in stream:
            break
        _assert_trace(fake_backend, "one ")
    finally:
        gc.enable()
