import functools
import logging
import threading
from typing import Any, AsyncIterator, Callable, Iterator, List, Optional, TypeVar

import cerebras.cloud.sdk as cerebras

from opik.api_objects import span, trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)

original_stream_iter_method = cerebras.Stream.__iter__
original_async_stream_aiter_method = cerebras.AsyncStream.__aiter__
original_stream_next_method = cerebras.Stream.__next__
original_async_stream_anext_method = cerebras.AsyncStream.__anext__
original_stream_close_method = cerebras.Stream.close
original_async_stream_close_method = cerebras.AsyncStream.close

_sync_stream_patched = False
_async_stream_patched = False
_patch_lock = threading.Lock()

StreamItem = TypeVar("StreamItem")
AggregatedResult = TypeVar("AggregatedResult")


def _shared_iter(tracked_iter: Callable) -> Callable:
    # Reuse the generator next() started. A plain for loop gets its own, so an
    # early break still ends the span at once instead of waiting for the GC.
    def __iter__(self: cerebras.Stream) -> Iterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_iter(self)

    return __iter__


def _shared_aiter(tracked_aiter: Callable) -> Callable:
    def __aiter__(self: cerebras.AsyncStream) -> AsyncIterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_aiter(self)

    return __aiter__


def _Stream__next__(self: cerebras.Stream) -> Any:
    # next() skips __iter__, so keep one tracked generator on the stream for it.
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return original_stream_next_method(self)
        self.opik_events = iter(self)
    return next(self.opik_events)


async def _AsyncStream__anext__(self: cerebras.AsyncStream) -> Any:
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return await original_async_stream_anext_method(self)
        self.opik_events = self.__aiter__()
    return await self.opik_events.__anext__()


def _Stream_close(self: cerebras.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far. If a
    # read is in progress elsewhere, it fails on the closed response and ends it.
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.gi_running:
            events.close()
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: cerebras.AsyncStream) -> None:
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.ag_running:
            await events.aclose()
    finally:
        await original_async_stream_close_method(self)


def _patch_sync_stream_class() -> None:
    # Install once and wrap whatever is on the class now, so a later tracked
    # client cannot restore an import-time snapshot over another wrapper.
    if _sync_stream_patched:
        return

    with _patch_lock:
        if _sync_stream_patched:
            return
        _install_sync_stream_class()


def _install_sync_stream_class() -> None:
    global original_stream_iter_method
    global original_stream_next_method
    global original_stream_close_method
    global _sync_stream_patched

    original_stream_iter_method = cerebras.Stream.__iter__
    original_stream_next_method = cerebras.Stream.__next__
    original_stream_close_method = cerebras.Stream.close

    def Stream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(self: cerebras.Stream) -> Iterator[StreamItem]:
            try:
                accumulated_items: List[StreamItem] = []
                error_info: Optional[ErrorInfoDict] = None
                for item in dunder_iter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from cerebras.Stream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    output = (
                        self.opik_generations_aggregator(accumulated_items)
                        if error_info is None
                        else None
                    )
                    self.opik_finally_callback(
                        output=output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    cerebras.Stream.__iter__ = _shared_iter(
        Stream__iter__decorator(original_stream_iter_method)
    )
    cerebras.Stream.__next__ = _Stream__next__
    cerebras.Stream.close = _Stream_close
    _sync_stream_patched = True


def _patch_async_stream_class() -> None:
    if _async_stream_patched:
        return

    with _patch_lock:
        if _async_stream_patched:
            return
        _install_async_stream_class()


def _install_async_stream_class() -> None:
    global original_async_stream_aiter_method
    global original_async_stream_anext_method
    global original_async_stream_close_method
    global _async_stream_patched

    original_async_stream_aiter_method = cerebras.AsyncStream.__aiter__
    original_async_stream_anext_method = cerebras.AsyncStream.__anext__
    original_async_stream_close_method = cerebras.AsyncStream.close

    def AsyncStream__aiter__decorator(dunder_aiter_func: Callable) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(self: cerebras.AsyncStream) -> AsyncIterator[StreamItem]:
            try:
                accumulated_items: List[StreamItem] = []
                error_info: Optional[ErrorInfoDict] = None
                async for item in dunder_aiter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from cerebras.AsyncStream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    output = (
                        self.opik_generations_aggregator(accumulated_items)
                        if error_info is None
                        else None
                    )
                    self.opik_finally_callback(
                        output=output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    cerebras.AsyncStream.__aiter__ = _shared_aiter(
        AsyncStream__aiter__decorator(original_async_stream_aiter_method)
    )
    cerebras.AsyncStream.__anext__ = _AsyncStream__anext__
    cerebras.AsyncStream.close = _AsyncStream_close
    _async_stream_patched = True


def patch_sync_stream(
    stream: cerebras.Stream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> cerebras.Stream:
    """Patch a ``cerebras.Stream`` so iterating over it ends the Opik span.

    Used when the caller does ``stream = client.chat.completions.create(stream=True)``
    and iterates over ``stream``.
    """
    _patch_sync_stream_class()

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    # Kept on the instance: the class wrapper is installed once and shared by
    # every later stream, including ones from a client with another provider.
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback

    return stream


def patch_async_stream(
    stream: cerebras.AsyncStream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> cerebras.AsyncStream:
    """Patch a ``cerebras.AsyncStream`` so iterating over it ends the Opik span."""
    _patch_async_stream_class()

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback

    return stream
