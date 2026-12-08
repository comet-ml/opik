import gc
import json

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai
from ....testlib import ANY, ANY_BUT_NONE, ANY_DICT, SpanModel, assert_equal

MODEL = "gpt-4o-mini"
WORDS = ["one ", "two ", "three"]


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


class _FailingStream(httpx.SyncByteStream):
    def __iter__(self):
        yield _sse_events()[0]
        raise httpx.ReadError("connection dropped")


def _handler(request):
    return httpx.Response(
        200,
        content=b"".join(_sse_events()),
        headers={"content-type": "text/event-stream"},
    )


def _failing_handler(request):
    return httpx.Response(
        200, stream=_FailingStream(), headers={"content-type": "text/event-stream"}
    )


def _sync_client(handler=_handler):
    return track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )


def _async_client():
    return track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(_handler)),
        )
    )


def _create_kwargs():
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_span(fake_backend, content, error_info=None):
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    expected_output = (
        None
        if error_info
        else {
            "choices": [
                {
                    "index": 0,
                    "message": {"role": "assistant", "content": content},
                    # A stream closed early never saw its finish_reason.
                    **({"finish_reason": "stop"} if content == "".join(WORDS) else {}),
                }
            ]
        }
    )
    assert_equal(
        SpanModel(
            id=ANY_BUT_NONE,
            type="llm",
            name="chat_completion_stream",
            input=ANY_DICT.containing(
                {"messages": [{"role": "user", "content": "hi"}]}
            ),
            output=expected_output,
            tags=["openai"],
            metadata=ANY_DICT,
            usage=ANY,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            spans=[],
            model=MODEL,
            provider="openai",
            error_info=error_info,
        ),
        fake_backend.trace_trees[0].spans[0],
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


@pytest.mark.parametrize(
    "how, expected",
    [
        ("next", "one two three"),
        ("next_then_loop", "one two three"),
        ("next_then_close", "one "),
    ],
)
def test_openai_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().chat.completions.create(**_create_kwargs())

    read = _read(stream, how)

    assert "".join(read) == expected
    _assert_span(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "how, expected",
    [
        ("next", "one two three"),
        ("next_then_loop", "one two three"),
        ("next_then_close", "one "),
    ],
)
async def test_openai_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())

    read = await _aread(stream, how)

    assert "".join(read) == expected
    _assert_span(fake_backend, expected)


def test_openai_stream__fails_while_read_with_next__span_ended_with_error(
    fake_backend,
):
    stream = _sync_client(_failing_handler).chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        next(stream)

    _assert_span(fake_backend, None, error_info=ANY_BUT_NONE)


def test_untracked_openai_stream__read_with_next__still_works(fake_backend):
    # A tracked call first, because the patch is installed on the openai classes.
    _sync_client().chat.completions.create(**_create_kwargs()).close()
    untracked = openai.OpenAI(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
    )
    stream = untracked.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    assert [c.choices[0].delta.content for c in stream] == ["two ", "three"]


def test_openai_stream__loop_broken_early__span_ended_without_gc(fake_backend):
    # The span must end when the loop breaks, not when a GC pass finds a cycle.
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**_create_kwargs())
        for chunk in stream:
            break
        _assert_span(fake_backend, "one ")
    finally:
        gc.enable()
