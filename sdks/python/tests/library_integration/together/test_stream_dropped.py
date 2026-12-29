"""Tests for ending track_together stream spans when a stream is dropped unread.

A stream returned by chat.completions.create(stream=True) may be dropped
without being read, or closed without being read. These tests run offline
against httpx.MockTransport and capture spans with fake_backend.
"""

import asyncio
import gc
import weakref

import together
import httpx
import pytest

import opik
from opik.integrations.together import track_together

from ... import llm_constants
from .. import stream_next_helpers as helpers

MODEL = llm_constants.TOGETHER_LLAMA
_handler = helpers.handler(httpx, MODEL)


def _sync_client():
    return track_together(
        together.Together(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
        )
    )


def _async_client():
    return track_together(
        together.AsyncTogether(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(_handler)),
        )
    )


def _assert_trace(fake_backend, content):
    if content is None:
        # Nothing was read, so the span ends with no output. The shared helper
        # would expect an aggregated message with content None instead.
        opik.flush_tracker()
        assert len(fake_backend.trace_trees) == 1
        tree = fake_backend.trace_trees[0]
        assert tree.output is None
        assert tree.spans[0].output is None
        assert tree.error_info is None
        assert tree.spans[0].error_info is None
        assert tree.end_time is not None
        assert tree.spans[0].end_time is not None
        return
    helpers.assert_trace(
        fake_backend,
        content,
        model=MODEL,
        provider="together",
        tags=["together"],
    )
    tree = fake_backend.trace_trees[0]
    assert tree.end_time is not None
    assert tree.spans[0].end_time is not None


def _span_ended(fake_backend) -> bool:
    opik.flush_tracker()
    trees = fake_backend.trace_trees
    return (
        len(trees) == 1
        and trees[0].end_time is not None
        and trees[0].spans[0].end_time is not None
    )


def test_together_stream__created_and_dropped_unread__ends_span_after_gc(fake_backend):
    # together.Stream keeps its own generator, which refers back to the stream, so a
    # dropped stream is released by cyclic GC rather than by refcounting.
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))
    stream_ref = weakref.ref(stream)
    del stream
    gc.collect()

    assert stream_ref() is None
    _assert_trace(fake_backend, None)


def test_together_stream__created_and_closed_unread__ends_span(fake_backend):
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))

    stream.close()

    _assert_trace(fake_backend, None)


def test_together_stream__context_manager_exited_unread__ends_span(fake_backend):
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))

    with stream:
        pass

    _assert_trace(fake_backend, None)


def test_together_stream__read_with_next_then_closed__ends_span_with_partial_output(
    fake_backend,
):
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))

    assert next(stream).choices[0].delta.content == helpers.WORDS[0]
    stream.close()

    _assert_trace(fake_backend, helpers.WORDS[0])


def test_together_stream__fully_read_then_closed_and_dropped__ends_span_once(
    fake_backend,
):
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))
    read = [chunk.choices[0].delta.content for chunk in stream]
    stream.close()
    del stream
    gc.collect()

    assert "".join(read) == "".join(helpers.WORDS)
    _assert_trace(fake_backend, "".join(helpers.WORDS))


def test_untracked_together_stream__closed_unread__still_works(fake_backend):
    # A tracked call first, because the patch is installed on the together classes.
    _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL)).close()
    untracked = together.Together(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
    )
    stream = untracked.chat.completions.create(**helpers.create_kwargs(MODEL))

    stream.close()

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1


async def _drop_async_stream(read_one: bool) -> None:
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )
    if read_one:
        await stream.__anext__()
    del stream


# An async stream may be released by cyclic GC rather than by refcounting, so
# the span is checked after gc.collect().


async def _close_async_stream(unread_exit: str) -> None:
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )
    if unread_exit == "close":
        await stream.close()
    else:
        async with stream:
            pass


def test_together_async_stream__created_and_dropped_unread__ends_span(fake_backend):
    asyncio.run(_drop_async_stream(read_one=False))
    gc.collect()

    _assert_trace(fake_backend, None)


@pytest.mark.asyncio
async def test_together_async_stream__created_and_closed_unread__ends_span(
    fake_backend,
):
    await _close_async_stream("close")

    _assert_trace(fake_backend, None)


@pytest.mark.asyncio
async def test_together_async_stream__context_manager_exited_unread__ends_span(
    fake_backend,
):
    await _close_async_stream("with")

    _assert_trace(fake_backend, None)


@pytest.mark.asyncio
async def test_together_async_stream__fully_read_then_closed__ends_span_once(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )
    read = [chunk.choices[0].delta.content async for chunk in stream]
    await stream.close()

    assert "".join(read) == "".join(helpers.WORDS)
    assert _span_ended(fake_backend)


@pytest.mark.asyncio
async def test_together_async_stream__read_with_anext_then_closed__ends_span_with_partial_output(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )

    assert (await stream.__anext__()).choices[0].delta.content == helpers.WORDS[0]
    await stream.close()

    _assert_trace(fake_backend, helpers.WORDS[0])


@pytest.mark.asyncio
async def test_together_async_stream__read_with_anext_then_dropped__ends_span(
    fake_backend,
):
    await _drop_async_stream(read_one=True)
    gc.collect()
    await asyncio.sleep(0.05)

    assert _span_ended(fake_backend)
