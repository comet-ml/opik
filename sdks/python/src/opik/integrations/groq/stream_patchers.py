import functools
import logging
import threading
import weakref
from typing import Any, AsyncIterator, Dict, Callable, Iterator, List, Optional, TypeVar

import groq

from opik.api_objects import span, trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)

original_stream_iter_method = groq.Stream.__iter__
original_async_stream_aiter_method = groq.AsyncStream.__aiter__
original_stream_next_method = groq.Stream.__next__
original_async_stream_anext_method = groq.AsyncStream.__anext__
original_stream_close_method = groq.Stream.close
original_async_stream_close_method = groq.AsyncStream.close

_sync_stream_patched = False
_async_stream_patched = False
_patch_lock = threading.Lock()

StreamItem = TypeVar("StreamItem")
AggregatedResult = TypeVar("AggregatedResult")


def _new_state() -> Dict[str, Any]:
    return {"items": [], "finished": False, "started": False}


def _finish(
    stream: Any,
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
) -> None:
    # One-shot: the stream's finalizer, close() and the tracked generator's
    # `finally` can all get here for the same stream, and only the first one
    # may end the span.
    state = stream.__dict__.get("opik_state")
    if state is None or state["finished"]:
        return
    state["finished"] = True
    if hasattr(stream, "opik_tracked_instance"):
        delattr(stream, "opik_tracked_instance")
    finalizer = stream.__dict__.get("opik_finalizer")
    if finalizer is not None:
        finalizer.detach()
    stream.opik_finally_callback(
        output=output,
        error_info=error_info,
        capture_output=True,
        generators_span_to_end=stream.span_to_end,
        generators_trace_to_end=stream.trace_to_end,
    )


def _end_abandoned_stream(
    state: Dict[str, Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    """End the span of a tracked stream that is collected before it finishes.

    The tracked generator's ``finally`` only runs once the generator has
    started, and a stream that is never read never starts it. The span is
    already popped from the decorator when the stream is returned, so a stream
    that is created and then dropped would leave it open for good. The
    finalizer is registered on the stream itself with ``weakref.finalize``.

    The callback arguments are kept apart from the stream, so the finalizer
    does not keep the stream alive. Stopping early is not an error, so whatever
    was read is aggregated and reported without one. A stream that was never
    read has no output.
    """
    if state["finished"]:
        return
    state["finished"] = True
    items = state["items"]
    finally_callback(
        output=generations_aggregator(items) if items else None,
        error_info=None,
        capture_output=True,
        generators_span_to_end=span_to_end,
        generators_trace_to_end=trace_to_end,
    )


def _finish_if_never_started(stream: Any) -> None:
    # Closing a generator that never started does not run its ``finally``, and
    # a stream closed before it was read has no tracked generator at all.
    state = stream.__dict__.get("opik_state")
    if state is None or state["started"]:
        return
    _finish(stream, output=None, error_info=None)


def _register_finalizer(
    stream: Any,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    stream.opik_state = _new_state()
    stream.opik_finalizer = weakref.finalize(
        stream,
        _end_abandoned_stream,
        stream.opik_state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )


def _shared_iter(tracked_iter: Callable) -> Callable:
    # Reuse the generator next() started. A plain for loop gets its own, so an
    # early break still ends the span at once instead of waiting for the GC.
    def __iter__(self: groq.Stream) -> Iterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_iter(self)

    return __iter__


def _shared_aiter(tracked_aiter: Callable) -> Callable:
    def __aiter__(self: groq.AsyncStream) -> AsyncIterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_aiter(self)

    return __aiter__


def _Stream__next__(self: groq.Stream) -> Any:
    # next() skips __iter__, so keep one tracked generator on the stream for it.
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return original_stream_next_method(self)
        self.opik_events = iter(self)
    return next(self.opik_events)


async def _AsyncStream__anext__(self: groq.AsyncStream) -> Any:
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return await original_async_stream_anext_method(self)
        self.opik_events = self.__aiter__()
    return await self.opik_events.__anext__()


def _Stream_close(self: groq.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far. If a
    # read is in progress elsewhere, it fails on the closed response and ends it.
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.gi_running:
            events.close()
        _finish_if_never_started(self)
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: groq.AsyncStream) -> None:
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.ag_running:
            await events.aclose()
        _finish_if_never_started(self)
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

    original_stream_iter_method = groq.Stream.__iter__
    original_stream_next_method = groq.Stream.__next__
    original_stream_close_method = groq.Stream.close

    def Stream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(self: groq.Stream) -> Iterator[StreamItem]:
            try:
                state = self.__dict__.get("opik_state")
                accumulated_items: List[StreamItem] = (
                    state["items"] if state is not None else []
                )
                if state is not None:
                    state["started"] = True
                error_info: Optional[ErrorInfoDict] = None
                for item in dunder_iter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from groq.Stream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    output = (
                        self.opik_generations_aggregator(accumulated_items)
                        if error_info is None
                        else None
                    )
                    _finish(self, output=output, error_info=error_info)

        return wrapper

    groq.Stream.__iter__ = _shared_iter(
        Stream__iter__decorator(original_stream_iter_method)
    )
    groq.Stream.__next__ = _Stream__next__
    groq.Stream.close = _Stream_close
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

    original_async_stream_aiter_method = groq.AsyncStream.__aiter__
    original_async_stream_anext_method = groq.AsyncStream.__anext__
    original_async_stream_close_method = groq.AsyncStream.close

    def AsyncStream__aiter__decorator(dunder_aiter_func: Callable) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(self: groq.AsyncStream) -> AsyncIterator[StreamItem]:
            try:
                state = self.__dict__.get("opik_state")
                accumulated_items: List[StreamItem] = (
                    state["items"] if state is not None else []
                )
                if state is not None:
                    state["started"] = True
                error_info: Optional[ErrorInfoDict] = None
                async for item in dunder_aiter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from groq.AsyncStream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    output = (
                        self.opik_generations_aggregator(accumulated_items)
                        if error_info is None
                        else None
                    )
                    _finish(self, output=output, error_info=error_info)

        return wrapper

    groq.AsyncStream.__aiter__ = _shared_aiter(
        AsyncStream__aiter__decorator(original_async_stream_aiter_method)
    )
    groq.AsyncStream.__anext__ = _AsyncStream__anext__
    groq.AsyncStream.close = _AsyncStream_close
    _async_stream_patched = True


def patch_sync_stream(
    stream: groq.Stream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> groq.Stream:
    """Patch a ``groq.Stream`` so iterating over it ends the Opik span.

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
    _register_finalizer(
        stream, span_to_end, trace_to_end, generations_aggregator, finally_callback
    )

    return stream


def patch_async_stream(
    stream: groq.AsyncStream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> groq.AsyncStream:
    """Patch a ``groq.AsyncStream`` so iterating over it ends the Opik span."""
    _patch_async_stream_class()

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback
    _register_finalizer(
        stream, span_to_end, trace_to_end, generations_aggregator, finally_callback
    )

    return stream
