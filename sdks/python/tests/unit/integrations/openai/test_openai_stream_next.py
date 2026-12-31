import asyncio
import gc
import json
import threading

import httpx
import openai
import pytest

import opik
from opik import context_storage
from opik.integrations.openai import (
    chat_completion_chunks_aggregator,
    openai_chat_completions_decorator,
    track_openai,
)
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


class _FailingStream(httpx.SyncByteStream):
    def __iter__(self):
        yield _sse_events()[0]
        raise httpx.ReadError("connection dropped")


class _AsyncFailingStream(httpx.AsyncByteStream):
    async def __aiter__(self):
        yield _sse_events()[0]
        raise httpx.ReadError("connection dropped")


class _BlockingStream(httpx.SyncByteStream):
    # After the first event, waits until the response is closed, then fails.
    def __init__(self):
        self.waiting = threading.Event()
        self.closed = threading.Event()

    def __iter__(self):
        yield _sse_events()[0]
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
        yield _sse_events()[0]
        self.waiting.set()
        await asyncio.wait_for(self.closed.wait(), 5)
        raise httpx.ReadError("response closed")

    async def aclose(self):
        self.closed.set()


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


def _sync_client(handler=_handler):
    return track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )


def _async_client(handler=_handler):
    return track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
        )
    )


def _create_kwargs():
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_trace(fake_backend, content, error_info=None):
    # The call made the trace too, so both must end with the same output.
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
            error_info=error_info,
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
def test_openai_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().chat.completions.create(**_create_kwargs())

    read = _read(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize("how, expected", READS)
async def test_openai_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())

    read = await _aread(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


def test_openai_stream__fails_while_read_with_next__span_ended_with_error(
    fake_backend,
):
    client = _sync_client(_stream_handler(_FailingStream()))
    stream = client.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        next(stream)

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_openai_async_stream__fails_while_read_with_anext__span_ended_with_error(
    fake_backend,
):
    client = _async_client(_stream_handler(_AsyncFailingStream()))
    stream = await client.chat.completions.create(**_create_kwargs())

    assert (await stream.__anext__()).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        await stream.__anext__()

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


def test_openai_stream__closed_while_next_runs_in_a_thread__close_does_not_raise(
    fake_backend,
):
    byte_stream = _BlockingStream()
    stream = _sync_client(_stream_handler(byte_stream)).chat.completions.create(
        **_create_kwargs()
    )
    assert next(stream).choices[0].delta.content == "one "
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

    assert [type(e) for e in errors] == [httpx.ReadError]
    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_openai_async_stream__closed_while_anext_runs_in_a_task__close_does_not_raise(
    fake_backend,
):
    byte_stream = _AsyncBlockingStream()
    client = _async_client(_stream_handler(byte_stream))
    stream = await client.chat.completions.create(**_create_kwargs())
    assert (await stream.__anext__()).choices[0].delta.content == "one "

    reader = asyncio.create_task(stream.__anext__())
    await asyncio.wait_for(byte_stream.waiting.wait(), 5)

    await stream.close()
    with pytest.raises(httpx.ReadError):
        await reader

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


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
        _assert_trace(fake_backend, "one ")
    finally:
        gc.enable()


@pytest.mark.asyncio
async def test_openai_async_stream__async_for_loop__span_ended_and_context_clean(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(**_create_kwargs())
    read = [chunk.choices[0].delta.content async for chunk in stream]

    assert "".join(read) == "one two three"
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None
    _assert_trace(fake_backend, "one two three")


@pytest.mark.asyncio
async def test_openai_async_stream__nested_inside_tracked_async_function__preserves_parent_span(
    fake_backend,
):
    @opik.track
    async def outer():
        parent_span_before = context_storage.top_span_data()
        stream = await _async_client().chat.completions.create(**_create_kwargs())
        # Exiting create() must keep the enclosing outer span on the context stack.
        assert context_storage.top_span_data() is parent_span_before
        read = [chunk.choices[0].delta.content async for chunk in stream]
        return "".join(read)

    result = await outer()

    assert result == "one two three"
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="outer",
            input={},
            output={"output": "one two three"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="outer",
                    type="general",
                    input={},
                    output={"output": "one two three"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[
                        SpanModel(
                            id=ANY_BUT_NONE,
                            type="llm",
                            name="chat_completion_stream",
                            input=ANY_DICT.containing(
                                {"messages": [{"role": "user", "content": "hi"}]}
                            ),
                            output={
                                "choices": [
                                    {
                                        "index": 0,
                                        "message": {
                                            "role": "assistant",
                                            "content": "one two three",
                                        },
                                        "finish_reason": "stop",
                                    }
                                ]
                            },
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
                )
            ],
        ),
        fake_backend.trace_trees[0],
    )


@pytest.mark.asyncio
async def test_openai_async_stream__trace_only_sync_passthrough__returns_stream_without_assertion(
    fake_backend,
):
    raw_async_client = openai.AsyncOpenAI(
        api_key="fake-api-key",
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(_handler)),
    )
    decorator_factory = (
        openai_chat_completions_decorator.OpenaiChatCompletionsTrackDecorator()
    )

    @decorator_factory.track(
        type="llm",
        name="chat_completion_create",
        generations_aggregator=chat_completion_chunks_aggregator.aggregate,
        create_duplicate_root_span=False,
    )
    def sync_passthrough():
        return raw_async_client.chat.completions.create(**_create_kwargs())

    stream = await sync_passthrough()
    read = [chunk.choices[0].delta.content async for chunk in stream]

    assert "".join(read) == "one two three"
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat_completion_create",
            input={},
            output={"output": ANY_BUT_NONE},
            tags=["openai"],
            metadata=ANY_DICT,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            error_info=None,
            spans=[],
        ),
        fake_backend.trace_trees[0],
    )
