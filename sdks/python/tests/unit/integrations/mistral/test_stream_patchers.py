import gc
import weakref
from typing import Any, Iterator, List, Optional
from unittest import mock

import pytest

from opik.api_objects import span, trace
from opik.integrations.mistral import stream_patchers


class _FakeSyncEventStream:
    """Mimics mistralai's EventStream: __iter__ returns self, driven by __next__."""

    def __init__(self, items: List[Any], fail_after: Optional[int] = None) -> None:
        self._iter: Iterator[Any] = iter(items)
        self._fail_after = fail_after
        self._count = 0
        self.closed = False

    def __iter__(self) -> "_FakeSyncEventStream":
        return self

    def __next__(self) -> Any:
        if self._fail_after is not None and self._count >= self._fail_after:
            raise RuntimeError("sync stream boom")
        item = next(self._iter)
        self._count += 1
        return item

    def __enter__(self) -> "_FakeSyncEventStream":
        return self

    def __exit__(self, exc_type: Any, exc_val: Any, exc_tb: Any) -> None:
        self.closed = True


class _FakeAsyncEventStream:
    """Mimics mistralai's EventStreamAsync: __aiter__ returns self, driven by __anext__."""

    def __init__(self, items: List[Any], fail_after: Optional[int] = None) -> None:
        self._items = list(items)
        self._idx = 0
        self._fail_after = fail_after
        self.closed = False

    def __aiter__(self) -> "_FakeAsyncEventStream":
        return self

    async def __anext__(self) -> Any:
        if self._fail_after is not None and self._idx >= self._fail_after:
            raise RuntimeError("async stream boom")
        if self._idx >= len(self._items):
            raise StopAsyncIteration
        item = self._items[self._idx]
        self._idx += 1
        return item

    async def __aenter__(self) -> "_FakeAsyncEventStream":
        return self

    async def __aexit__(self, exc_type: Any, exc_val: Any, exc_tb: Any) -> None:
        self.closed = True


def _make_span_and_trace():
    return (
        span.SpanData(trace_id="trace-1", name="mistral_stream"),
        trace.TraceData(id="trace-1", name="mistral_stream"),
    )


def test_sync_event_stream__read_with_next__ends_span_once_with_aggregated_output():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    assert next(stream) == "a"
    assert next(stream) == "b"
    with pytest.raises(StopIteration):
        next(stream)

    callback.assert_called_once_with(
        output={"text": "ab"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__dropped_without_iterating__ends_span_on_gc():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    del stream
    gc.collect()

    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__context_manager_exit_after_next__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b", "c"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    with stream as s:
        assert next(s) == "a"

    assert stream.closed is True
    callback.assert_called_once_with(
        output={"text": "a"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__untracked_instance__is_not_affected():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    _ = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["tracked"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    untracked = _FakeSyncEventStream(["u1", "u2"])
    assert list(untracked) == ["u1", "u2"]
    callback.assert_not_called()


@pytest.mark.asyncio
async def test_async_event_stream__read_with_anext__ends_span_once_with_aggregated_output():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    assert await stream.__anext__() == "x"
    assert await stream.__anext__() == "y"
    with pytest.raises(StopAsyncIteration):
        await stream.__anext__()

    callback.assert_called_once_with(
        output={"text": "xy"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__dropped_without_iterating__ends_span_on_gc():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    del stream
    gc.collect()

    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__context_manager_exit_after_anext__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y", "z"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    async with stream as s:
        assert await s.__anext__() == "x"

    assert stream.closed is True
    callback.assert_called_once_with(
        output={"text": "x"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__exception_during_iteration__records_error_info():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y"], fail_after=1),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    with pytest.raises(RuntimeError, match="async stream boom"):
        async for _ in stream:
            pass

    callback.assert_called_once()
    kwargs = callback.call_args.kwargs
    assert kwargs["output"] is None
    assert kwargs["error_info"]["exception_type"] == "RuntimeError"


def test_sync_event_stream__dropped_after_next__is_freed_without_cyclic_gc():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    assert next(stream) == "a"
    stream_ref = weakref.ref(stream)
    gc.disable()
    try:
        del stream
        assert stream_ref() is None
    finally:
        gc.enable()

    callback.assert_called_once_with(
        output={"text": "a"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__dropped_after_anext__is_freed_without_cyclic_gc():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    assert await stream.__anext__() == "a"
    stream_ref = weakref.ref(stream)
    gc.disable()
    try:
        del stream
        assert stream_ref() is None
    finally:
        gc.enable()

    callback.assert_called_once_with(
        output={"text": "a"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__iterator_close_after_next__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b", "c"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    it = iter(stream)
    assert next(it) == "a"
    it.close()

    callback.assert_called_once_with(
        output={"text": "a"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__iterator_aclose_after_anext__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y", "z"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    it = aiter(stream)
    assert await anext(it) == "x"
    await it.aclose()

    callback.assert_called_once_with(
        output={"text": "x"},
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__context_exit_with_uniterated_iterator__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    with stream:
        iter(stream)

    assert stream.closed is True
    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__context_exit_with_uniterated_iterator__ends_span_immediately():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    async with stream:
        aiter(stream)

    assert stream.closed is True
    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


def test_sync_event_stream__uniterated_iterator_close__ends_span_once():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_sync_event_stream(
        stream=_FakeSyncEventStream(["a", "b"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    with stream:
        it = iter(stream)
        it.close()
        callback.assert_called_once()
        it.close()

    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )


@pytest.mark.asyncio
async def test_async_event_stream__uniterated_iterator_aclose__ends_span_once():
    span_data, trace_data = _make_span_and_trace()
    callback = mock.Mock()
    stream = stream_patchers.patch_async_event_stream(
        stream=_FakeAsyncEventStream(["x", "y"]),
        span_to_end=span_data,
        trace_to_end=trace_data,
        generations_aggregator=lambda items: {"text": "".join(items)},
        finally_callback=callback,
    )

    async with stream:
        it = aiter(stream)
        await it.aclose()
        callback.assert_called_once()
        await it.aclose()

    callback.assert_called_once_with(
        output=None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_data,
        generators_trace_to_end=trace_data,
    )
