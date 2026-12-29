import asyncio
import gc
import threading

import cerebras.cloud.sdk as cerebras
import pytest

try:
    # cerebras_cloud_sdk>=2 moved from httpx to httpx2
    import httpx2 as httpx
except ImportError:
    import httpx

import opik
from opik.integrations.cerebras import stream_patchers, track_cerebras

from ... import llm_constants
from ...testlib import ANY_BUT_NONE
from .. import stream_next_helpers as helpers

MODEL = llm_constants.CEREBRAS_LLAMA
_CHUNK_EXTRA = {"system_fingerprint": "fp_test"}
_handler = helpers.handler(httpx, MODEL, extra=_CHUNK_EXTRA)
_FailingStream, _AsyncFailingStream = helpers.failing_streams(
    httpx, MODEL, extra=_CHUNK_EXTRA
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


def _assert_trace(fake_backend, content, error_info=None, provider="cerebras"):
    helpers.assert_trace(
        fake_backend,
        content,
        model=MODEL,
        provider=provider,
        tags=["cerebras"],
        error_info=error_info,
    )


@pytest.mark.parametrize("how, expected", helpers.READS)
def test_cerebras_stream__read_with_next__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))

    read = helpers.read(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


@pytest.mark.asyncio
@pytest.mark.parametrize("how, expected", helpers.READS)
async def test_cerebras_async_stream__read_with_anext__span_ended_with_every_chunk_read(
    fake_backend, how, expected
):
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )

    read = await helpers.aread(stream, how)

    assert "".join(read) == expected
    _assert_trace(fake_backend, expected)


def test_cerebras_stream__fails_while_read_with_next__span_ended_with_error(
    fake_backend,
):
    client = _sync_client(helpers.stream_handler(httpx, _FailingStream()))
    stream = client.chat.completions.create(**helpers.create_kwargs(MODEL))

    assert next(stream).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        next(stream)

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


@pytest.mark.asyncio
async def test_cerebras_async_stream__fails_while_read_with_anext__span_ended_with_error(
    fake_backend,
):
    client = _async_client(helpers.stream_handler(httpx, _AsyncFailingStream()))
    stream = await client.chat.completions.create(**helpers.create_kwargs(MODEL))

    assert (await stream.__anext__()).choices[0].delta.content == "one "
    with pytest.raises(httpx.ReadError):
        await stream.__anext__()

    _assert_trace(fake_backend, None, error_info=ANY_BUT_NONE)


def test_untracked_cerebras_stream__read_with_next__still_works(fake_backend):
    # A tracked call first, because the patch is installed on the cerebras classes.
    _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL)).close()
    untracked = cerebras.Cerebras(
        api_key="fake-api-key",
        http_client=cerebras.DefaultHttpxClient(
            transport=httpx.MockTransport(_handler)
        ),
    )
    stream = untracked.chat.completions.create(**helpers.create_kwargs(MODEL))

    assert next(stream).choices[0].delta.content == "one "
    assert [c.choices[0].delta.content for c in stream] == ["two ", "three"]


def test_cerebras_stream__loop_broken_early__span_ended_without_gc(fake_backend):
    gc.disable()
    try:
        stream = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))
        for chunk in stream:
            break
        _assert_trace(fake_backend, "one ")
    finally:
        gc.enable()


@pytest.mark.asyncio
async def test_cerebras_async_stream__loop_broken_early__span_ended_with_partial_output(
    fake_backend,
):
    stream = await _async_client().chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )
    async for chunk in stream:
        break
    # A dropped async iterator is closed by the event loop on its next turn.
    await asyncio.sleep(0.05)
    _assert_trace(fake_backend, "one ")


def test_cerebras_stream__two_clients_patched_before_read__each_keeps_its_own_provider(
    fake_backend,
):
    first = _sync_client(provider="provider-a").chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )
    second = _sync_client(provider="provider-b").chat.completions.create(
        **helpers.create_kwargs(MODEL)
    )

    assert "".join(c.choices[0].delta.content for c in first) == "".join(helpers.WORDS)
    assert "".join(c.choices[0].delta.content for c in second) == "".join(helpers.WORDS)

    opik.flush_tracker()
    providers = sorted(tree.spans[0].provider for tree in fake_backend.trace_trees)
    assert providers == ["provider-a", "provider-b"]
    assert all(tree.spans[0].end_time is not None for tree in fake_backend.trace_trees)


def test_cerebras_stream__patched_again_after_foreign_wrapper__wrapper_and_untracked_stay(
    fake_backend,
):
    _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL)).close()
    patched_next = cerebras.Stream.__next__
    calls = {"count": 0}

    def foreign_next(self):
        calls["count"] += 1
        return patched_next(self)

    cerebras.Stream.__next__ = foreign_next
    try:
        tracked = _sync_client().chat.completions.create(**helpers.create_kwargs(MODEL))
        assert next(tracked).choices[0].delta.content == "one "
        assert "".join(c.choices[0].delta.content for c in tracked) == "two three"

        untracked = cerebras.Cerebras(
            api_key="fake-api-key",
            http_client=cerebras.DefaultHttpxClient(
                transport=httpx.MockTransport(_handler)
            ),
        ).chat.completions.create(**helpers.create_kwargs(MODEL))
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
        tree.spans[0].output["choices"][0]["message"]["content"]
        == "".join(helpers.WORDS)
        for tree in ended
    )


def test_cerebras_stream__concurrent_first_patch__installs_wrapper_once(fake_backend):
    cerebras.Stream.__iter__ = stream_patchers.original_stream_iter_method
    cerebras.Stream.__next__ = stream_patchers.original_stream_next_method
    cerebras.Stream.close = stream_patchers.original_stream_close_method
    stream_patchers._sync_stream_patched = False

    barrier = threading.Barrier(8)
    errors = []

    def patch_once():
        barrier.wait()
        try:
            stream = _sync_client().chat.completions.create(
                **helpers.create_kwargs(MODEL)
            )
            assert next(stream).choices[0].delta.content == "one "
            stream.close()
        except Exception as exception:
            errors.append(exception)

    threads = [threading.Thread(target=patch_once) for _ in range(8)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    assert errors == []
    assert (
        stream_patchers.original_stream_next_method
        is not stream_patchers._Stream__next__
    )
    assert cerebras.Stream.__next__ is stream_patchers._Stream__next__

    untracked = cerebras.Cerebras(
        api_key="fake-api-key",
        http_client=cerebras.DefaultHttpxClient(
            transport=httpx.MockTransport(_handler)
        ),
    ).chat.completions.create(**helpers.create_kwargs(MODEL))
    assert next(untracked).choices[0].delta.content == "one "
