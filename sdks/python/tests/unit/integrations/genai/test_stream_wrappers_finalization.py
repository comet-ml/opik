"""Unit tests for ending ``track_genai`` streaming spans exactly once.

A stream returned by ``generate_content_stream`` may be dropped without being
read to the end. These tests run fully offline: the client methods are
replaced with stand-ins that yield locally built chunks, and the spans are
captured by the ``fake_backend`` fixture.
"""

import asyncio
import gc
import time
from typing import Any, Callable, List

import pytest
from google import genai
from google.genai import types as genai_types

import opik
from opik.decorator import base_track_decorator
from opik.integrations.genai import track_genai

MODEL = "gemini-2.5-flash"
TIMEOUT_SECONDS = 5.0
SETTLE_SECONDS = 0.1
POLL_INTERVAL_SECONDS = 0.005


def _chunk(text: str) -> genai_types.GenerateContentResponse:
    return genai_types.GenerateContentResponse.model_validate(
        {
            "candidates": [
                {
                    "content": {"role": "model", "parts": [{"text": text}]},
                    "finish_reason": "STOP",
                }
            ],
            "model_version": MODEL,
        }
    )


CHUNKS = [_chunk("Hel"), _chunk("lo")]


def _text_of(output: Any) -> Any:
    if output is None:
        return None
    return "".join(
        part["text"] or "" for part in output["candidates"][0]["content"]["parts"]
    )


class _EndCalls:
    """Counts how many times a stream's span is ended."""

    def __init__(self) -> None:
        self.count = 0


@pytest.fixture
def end_calls(monkeypatch) -> _EndCalls:
    calls = _EndCalls()
    original = base_track_decorator.BaseTrackDecorator._after_call

    def counting_after_call(self, *args, **kwargs):
        if kwargs.get("generators_span_to_end") is not None:
            calls.count += 1
        return original(self, *args, **kwargs)

    monkeypatch.setattr(
        base_track_decorator.BaseTrackDecorator, "_after_call", counting_after_call
    )
    return calls


def _sync_client() -> Any:
    client = genai.Client(api_key="test-key")

    def stand_in(**kwargs):
        def chunks():
            yield from CHUNKS

        return chunks()

    client.models.generate_content_stream = stand_in
    return track_genai(client)


def _async_client(fail_after_first: bool = False) -> Any:
    client = genai.Client(api_key="test-key")

    async def stand_in(**kwargs):
        async def chunks():
            yield CHUNKS[0]
            if fail_after_first:
                raise RuntimeError("stream broke")
            yield CHUNKS[1]

        return chunks()

    client.aio.models.generate_content_stream = stand_in
    return track_genai(client)


def _trees(fake_backend) -> List[Any]:
    opik.flush_tracker()
    return list(fake_backend.trace_trees)


def _assert_ended(fake_backend, expected_text: Any) -> Any:
    trees = _trees(fake_backend)
    assert len(trees) == 1
    trace = trees[0]
    span = trace.spans[0]
    assert trace.end_time is not None
    assert span.end_time is not None
    assert _text_of(span.output) == expected_text
    return span


def _collect_until(predicate: Callable[[], bool]) -> None:
    deadline = time.monotonic() + TIMEOUT_SECONDS
    while not predicate():
        gc.collect()
        time.sleep(POLL_INTERVAL_SECONDS)
        if time.monotonic() > deadline:
            raise AssertionError(f"stream not finalized within {TIMEOUT_SECONDS}s")


def _ended_tree_count(fake_backend) -> int:
    return sum(
        1
        for tree in _trees(fake_backend)
        if tree.end_time is not None and tree.spans[0].end_time is not None
    )


# --- sync -------------------------------------------------------------------


def test_sync_stream__never_iterated_and_dropped__ends_span_and_trace(
    fake_backend, end_calls
):
    client = _sync_client()

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    del stream
    gc.collect()

    _assert_ended(fake_backend, None)
    assert end_calls.count == 1


def test_sync_stream__fully_iterated__ends_once_with_aggregated_output(
    fake_backend, end_calls
):
    client = _sync_client()

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    assert list(stream) == CHUNKS
    del stream
    gc.collect()

    _assert_ended(fake_backend, "Hello")
    assert end_calls.count == 1


def test_sync_stream__partially_read_then_closed__ends_once_with_partial_output(
    fake_backend, end_calls
):
    client = _sync_client()

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    next(stream)
    stream.close()
    del stream
    gc.collect()

    _assert_ended(fake_backend, "Hel")
    assert end_calls.count == 1


def test_sync_stream__partially_read_then_dropped__ends_once_with_partial_output(
    fake_backend, end_calls
):
    client = _sync_client()

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    next(stream)
    del stream
    gc.collect()

    _assert_ended(fake_backend, "Hel")
    assert end_calls.count == 1


def test_sync_stream__dropped_in_reference_cycle__ends_span_and_trace(
    fake_backend, end_calls
):
    client = _sync_client()

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    cycle = {"stream": stream}
    cycle["self"] = cycle
    del stream, cycle
    gc.collect()

    _assert_ended(fake_backend, None)
    assert end_calls.count == 1


def test_sync_stream__error_while_iterating__ends_once_with_error(
    fake_backend, end_calls
):
    client = genai.Client(api_key="test-key")

    def stand_in(**kwargs):
        def chunks():
            yield CHUNKS[0]
            raise RuntimeError("stream broke")

        return chunks()

    client.models.generate_content_stream = stand_in
    client = track_genai(client)

    stream = client.models.generate_content_stream(model=MODEL, contents="Hi")
    with pytest.raises(RuntimeError, match="stream broke"):
        list(stream)
    del stream
    gc.collect()

    span = _assert_ended(fake_backend, None)
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RuntimeError"
    assert end_calls.count == 1


# --- async ------------------------------------------------------------------


def test_async_stream__never_iterated_and_dropped__ends_span_and_trace(
    fake_backend, end_calls
):
    client = _async_client()

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        del stream

    asyncio.run(drive())
    gc.collect()

    _collect_until(lambda: _ended_tree_count(fake_backend) == 1)
    _assert_ended(fake_backend, None)
    assert end_calls.count == 1


def test_async_stream__partially_read_then_dropped__ends_once_with_partial_output(
    fake_backend, end_calls
):
    client = _async_client()

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        await stream.__anext__()
        del stream

    asyncio.run(drive())
    gc.collect()

    _collect_until(lambda: _ended_tree_count(fake_backend) == 1)
    _assert_ended(fake_backend, "Hel")
    assert end_calls.count == 1


def test_async_stream__partially_read_loop_closed_without_shutdown__ends_with_partial(
    fake_backend, end_calls
):
    """No ``shutdown_asyncgens()``, so only the weakref finalizer can end it."""
    client = _async_client()
    holder = {}

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        await stream.__anext__()
        holder["stream"] = stream

    loop = asyncio.new_event_loop()
    try:
        loop.run_until_complete(drive())
    finally:
        loop.close()
    holder.clear()
    gc.collect()

    _collect_until(lambda: _ended_tree_count(fake_backend) == 1)
    time.sleep(SETTLE_SECONDS)
    gc.collect()
    _assert_ended(fake_backend, "Hel")
    assert end_calls.count == 1


def test_async_stream__fully_iterated__ends_once_with_aggregated_output(
    fake_backend, end_calls
):
    client = _async_client()

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        return [chunk async for chunk in stream]

    assert asyncio.run(drive()) == CHUNKS
    gc.collect()

    _assert_ended(fake_backend, "Hello")
    assert end_calls.count == 1


def test_async_stream__partially_read_then_aclosed__ends_once_with_partial_output(
    fake_backend, end_calls
):
    client = _async_client()

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        await stream.__anext__()
        await stream.aclose()

    asyncio.run(drive())
    gc.collect()

    _assert_ended(fake_backend, "Hel")
    assert end_calls.count == 1


def test_async_stream__error_while_iterating__ends_once_with_error(
    fake_backend, end_calls
):
    client = _async_client(fail_after_first=True)

    async def drive():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Hi"
        )
        return [chunk async for chunk in stream]

    with pytest.raises(RuntimeError, match="stream broke"):
        asyncio.run(drive())
    gc.collect()

    span = _assert_ended(fake_backend, None)
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RuntimeError"
    assert end_calls.count == 1
