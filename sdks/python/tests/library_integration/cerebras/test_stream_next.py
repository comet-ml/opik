import asyncio
import gc
import json

import cerebras.cloud.sdk as cerebras
import pytest

try:
    # cerebras_cloud_sdk>=2 moved from httpx to httpx2
    import httpx2 as httpx
except ImportError:
    import httpx

import opik
from opik.integrations.cerebras import track_cerebras
from ...testlib import (
    ANY,
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

MODEL = "llama-3.3-70b"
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
        "system_fingerprint": "fp_test",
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


class _AsyncFailingStream(httpx.AsyncByteStream):
    async def __aiter__(self):
        yield _sse_events()[0]
        raise httpx.ReadError("connection dropped")


def _handler(request):
    return httpx.Response(
        200,
        content=b"".join(_sse_events()),
        headers={"content-type": "text/event-stream"},
    )


def _stream_handler(byte_stream):
    return lambda request: httpx.Response(
        200, stream=byte_stream, headers={"content-type": "text/event-stream"}
    )


def _sync_client(handler=_handler, provider=None):
    return track_cerebras(
        cerebras.Cerebras(
            api_key="fake-api-key",
            http_client=cerebras.DefaultHttpxClient(
                transport=httpx.MockTransport(handler)
            ),
        ),
        provider=provider,
    )


def _async_client(handler=_handler):
    return track_cerebras(
        cerebras.AsyncCerebras(
            api_key="fake-api-key",
            http_client=cerebras.DefaultAsyncHttpxClient(
                transport=httpx.MockTransport(handler)
            ),
        )
    )


def _create_kwargs():
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_trace(fake_backend, content, error_info=None, provider="cerebras"):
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
                    **({"finish_reason": "stop"} if content == "".join(WORDS) else {}),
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
            tags=["cerebras"],
            metadata=ANY_DICT,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            error_info=error_info,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="chat_completion_stream",
                    input=expected_input,
                    output=expected_output,
                    tags=["cerebras"],
                    metadata=ANY_DICT,
                    usage=ANY,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    model=MODEL,
                    provider=provider,
                    error_info=error_info,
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
def test_cerebras_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().chat.completions.create(**_create_kwargs())

    read = _read(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize("how, expected", READS)
async def test_cerebras_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())

    read = await _aread(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


def test_cerebras_stream__fails_while_read_with_next__span_ended_with_error(
    fake_backend,
):
    client = _sync_client(_stream_handler(_FailingStream()))
    stream = client.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        next(stream)

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_cerebras_async_stream__fails_while_read_with_anext__span_ended_with_error(
    fake_backend,
):
    client = _async_client(_stream_handler(_AsyncFailingStream()))
    stream = await client.chat.completions.create(**_create_kwargs())

    assert (await stream.__anext__()).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        await stream.__anext__()

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


def test_untracked_cerebras_stream__read_with_next__still_works(fake_backend):
    # A tracked call first, because the patch is installed on the cerebras classes.
    _sync_client().chat.completions.create(**_create_kwargs()).close()
    untracked = cerebras.Cerebras(
        api_key="fake-api-key",
        http_client=cerebras.DefaultHttpxClient(
            transport=httpx.MockTransport(_handler)
        ),
    )
    stream = untracked.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    assert [c.choices[0].delta.content for c in stream] == ["two ", "three"]


def test_cerebras_stream__loop_broken_early__span_ended_without_gc(fake_backend):
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**_create_kwargs())
        for chunk in stream:
            break
        _assert_trace(fake_backend, "one ")
    finally:
        gc.enable()


@pytest.mark.asyncio
async def test_cerebras_async_stream__loop_broken_early__span_ended_with_partial_output(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())
    async for chunk in stream:
        break
    # A dropped async iterator is closed by the event loop on its next turn.
    await asyncio.sleep(0.05)
    _assert_trace(fake_backend, "one ")


def test_cerebras_stream__two_clients_patched_before_read__each_keeps_its_own_provider(
    fake_backend,
):
    first = _sync_client(provider="provider-a").chat.completions.create(
        **_create_kwargs()
    )
    second = _sync_client(provider="provider-b").chat.completions.create(
        **_create_kwargs()
    )

    assert "".join(c.choices[0].delta.content for c in first) == "".join(WORDS)
    assert "".join(c.choices[0].delta.content for c in second) == "".join(WORDS)

    opik.flush_tracker()
    providers = sorted(tree.spans[0].provider for tree in fake_backend.trace_trees)
    assert providers == ["provider-a", "provider-b"]
    assert all(tree.spans[0].end_time is not None for tree in fake_backend.trace_trees)


def test_cerebras_stream__patched_again_after_foreign_wrapper__wrapper_and_untracked_stay(
    fake_backend,
):
    _sync_client().chat.completions.create(**_create_kwargs()).close()
    patched_next = cerebras.Stream.__next__
    calls = {"count": 0}

    def foreign_next(self):
        calls["count"] += 1
        return patched_next(self)

    cerebras.Stream.__next__ = foreign_next
    try:
        tracked = _sync_client().chat.completions.create(**_create_kwargs())
        assert next(tracked).choices[0].delta.content == "one "
        assert "".join(c.choices[0].delta.content for c in tracked) == "two three"

        untracked = cerebras.Cerebras(
            api_key="fake-api-key",
            http_client=cerebras.DefaultHttpxClient(
                transport=httpx.MockTransport(_handler)
            ),
        ).chat.completions.create(**_create_kwargs())
        assert next(untracked).choices[0].delta.content == "one "
        assert cerebras.Stream.__next__ is foreign_next
        assert calls["count"] >= 2
    finally:
        cerebras.Stream.__next__ = patched_next

    opik.flush_tracker()
    ended = [
        tree
        for tree in fake_backend.trace_trees
        if tree.spans and tree.spans[0].end_time is not None
    ]
    assert any(
        tree.spans[0].output["choices"][0]["message"]["content"] == "".join(WORDS)
        for tree in ended
    )
