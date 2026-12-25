import logging
import threading
import weakref
from typing import Any, AsyncIterator, Callable, Dict, Iterator, List, Optional, Tuple

from opik.api_objects import span, trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)

# The stream classes (mistralai's EventStream / EventStreamAsync) live in an
# internal module, so instead of importing them we operate on ``type(stream)``
# of the object chat.stream()/stream_async() returns. Their ``__iter__`` /
# ``__aiter__`` return ``self`` and iteration is driven by ``__next__`` /
# ``__anext__`` (pulling from an internal generator), so we patch each stream
# class once and drive the saved original ``__next__`` / ``__anext__``.

_patch_lock = threading.Lock()
_patched_sync_classes: Dict[
    type, Tuple[Optional[Callable], Callable, Optional[Callable]]
] = {}
_patched_async_classes: Dict[
    type, Tuple[Optional[Callable], Callable, Optional[Callable]]
] = {}


def _finish_stream(
    state: Dict[str, Any],
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    if state["finished"]:
        return
    state["finished"] = True
    finally_callback(
        output=output,
        error_info=error_info,
        capture_output=True,
        generators_span_to_end=span_to_end,
        generators_trace_to_end=trace_to_end,
    )


def _end_abandoned_stream(
    state: Dict[str, Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    items = state["items"]
    _finish_stream(
        state,
        output=generations_aggregator(items) if items else None,
        error_info=None,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        finally_callback=finally_callback,
    )


def _finish_unstarted_stream(stream: Any) -> None:
    # Closing a generator that never started does not run its ``finally`` block,
    # so finalize the span/trace here instead. ``_finish_stream`` keeps this
    # exactly-once even if the stream is finalized again later.
    if hasattr(stream, "opik_tracked_instance"):
        delattr(stream, "opik_tracked_instance")
    finalizer: Optional[weakref.finalize] = stream.__dict__.get("opik_finalizer")
    if finalizer is not None:
        finalizer.detach()
    _end_abandoned_stream(
        stream.opik_state,
        stream.span_to_end,
        stream.trace_to_end,
        stream.opik_generations_aggregator,
        stream.opik_finally_callback,
    )


# Iterator returned to callers. Holds the stream strongly so a temporary stream
# stays alive for a for-loop, while the tracked generator stored on the stream
# keeps only a weak reference, avoiding a cycle that delays collection until GC.
class _SyncIteratorProxy:
    def __init__(self, stream: Any, events: Iterator[Any]) -> None:
        self._stream = stream
        self._events = events

    def __iter__(self) -> "_SyncIteratorProxy":
        return self

    def __next__(self) -> Any:
        return next(self._events)

    def close(self) -> None:
        events: Any = self._events
        unstarted = not self._stream.opik_state["started"]
        events.close()
        if unstarted:
            _finish_unstarted_stream(self._stream)


# Async iterator returned to callers. See ``_SyncIteratorProxy``.
class _AsyncIteratorProxy:
    def __init__(self, stream: Any, events: AsyncIterator[Any]) -> None:
        self._stream = stream
        self._events = events

    def __aiter__(self) -> "_AsyncIteratorProxy":
        return self

    async def __anext__(self) -> Any:
        return await self._events.__anext__()

    async def aclose(self) -> None:
        events: Any = self._events
        unstarted = not self._stream.opik_state["started"]
        await events.aclose()
        if unstarted:
            _finish_unstarted_stream(self._stream)


def _ensure_sync_class_patched(stream_cls: Any) -> None:
    if stream_cls in _patched_sync_classes:
        return

    with _patch_lock:
        if stream_cls in _patched_sync_classes:
            return

        original_iter = getattr(stream_cls, "__iter__", None)
        original_next = stream_cls.__next__
        original_exit = getattr(stream_cls, "__exit__", None)
        _patched_sync_classes[stream_cls] = (
            original_iter,
            original_next,
            original_exit,
        )

        def _tracked_iter(stream_ref: "weakref.ReferenceType[Any]") -> Iterator[Any]:
            self = stream_ref()
            if self is None:
                return
            state: Dict[str, Any] = self.opik_state
            state["started"] = True
            error_info: Optional[ErrorInfoDict] = None
            try:
                while True:
                    try:
                        item = original_next(self)
                    except StopIteration:
                        break
                    state["items"].append(item)
                    # Drop strong references before suspending so the generator
                    # frame does not keep the stream alive across next() calls.
                    del self
                    del item
                    yield state["items"][-1]
                    self = stream_ref()
                    if self is None:
                        return
            except GeneratorExit:
                raise
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from mistralai event stream.",
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            except BaseException as exception:
                LOGGER.debug(
                    "Mistralai event stream interrupted: %s",
                    type(exception).__name__,
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise
            finally:
                self = stream_ref()
                if self is not None:
                    if hasattr(self, "opik_tracked_instance"):
                        delattr(self, "opik_tracked_instance")
                    finalizer: Optional[weakref.finalize] = self.__dict__.get(
                        "opik_finalizer"
                    )
                    if finalizer is not None:
                        finalizer.detach()
                    output = (
                        self.opik_generations_aggregator(state["items"])
                        if error_info is None
                        else None
                    )
                    _finish_stream(
                        state,
                        output=output,
                        error_info=error_info,
                        span_to_end=self.span_to_end,
                        trace_to_end=self.trace_to_end,
                        finally_callback=self.opik_finally_callback,
                    )

        def _events_for(self: Any) -> Iterator[Any]:
            events = self.__dict__.get("opik_events")
            if events is None:
                events = _tracked_iter(weakref.ref(self))
                self.opik_events = events
            return events

        def __iter__(self: Any) -> Iterator[Any]:
            if "opik_events" not in self.__dict__ and not hasattr(
                self, "opik_tracked_instance"
            ):
                return original_iter(self) if original_iter is not None else self
            return _SyncIteratorProxy(self, _events_for(self))

        def __next__(self: Any) -> Any:
            # next() skips __iter__, so keep one tracked generator on the stream for it.
            if "opik_events" not in self.__dict__ and not hasattr(
                self, "opik_tracked_instance"
            ):
                return original_next(self)
            return next(_events_for(self))

        stream_cls.__iter__ = __iter__
        stream_cls.__next__ = __next__

        if original_exit is not None:

            def __exit__(self: Any, *args: Any) -> Any:
                try:
                    events = self.__dict__.get("opik_events")
                    if events is not None and not events.gi_running:
                        unstarted = not self.opik_state["started"]
                        events.close()
                        if unstarted:
                            _finish_unstarted_stream(self)
                    elif hasattr(self, "opik_tracked_instance"):
                        delattr(self, "opik_tracked_instance")
                        finalizer: Optional[weakref.finalize] = self.__dict__.get(
                            "opik_finalizer"
                        )
                        if finalizer is not None:
                            finalizer.detach()
                        _end_abandoned_stream(
                            self.opik_state,
                            self.span_to_end,
                            self.trace_to_end,
                            self.opik_generations_aggregator,
                            self.opik_finally_callback,
                        )
                finally:
                    result = original_exit(self, *args)
                return result

            stream_cls.__exit__ = __exit__


def _ensure_async_class_patched(stream_cls: Any) -> None:
    if stream_cls in _patched_async_classes:
        return

    with _patch_lock:
        if stream_cls in _patched_async_classes:
            return

        original_aiter = getattr(stream_cls, "__aiter__", None)
        original_anext = stream_cls.__anext__
        original_aexit = getattr(stream_cls, "__aexit__", None)
        _patched_async_classes[stream_cls] = (
            original_aiter,
            original_anext,
            original_aexit,
        )

        async def _tracked_aiter(
            stream_ref: "weakref.ReferenceType[Any]",
        ) -> AsyncIterator[Any]:
            self = stream_ref()
            if self is None:
                return
            state: Dict[str, Any] = self.opik_state
            state["started"] = True
            error_info: Optional[ErrorInfoDict] = None
            try:
                while True:
                    try:
                        item = await original_anext(self)
                    except StopAsyncIteration:
                        break
                    state["items"].append(item)
                    # Drop strong references before suspending so the generator
                    # frame does not keep the stream alive across __anext__ calls.
                    del self
                    del item
                    yield state["items"][-1]
                    self = stream_ref()
                    if self is None:
                        return
            except GeneratorExit:
                raise
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from mistralai async event stream.",
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            except BaseException as exception:
                LOGGER.debug(
                    "Mistralai async event stream interrupted: %s",
                    type(exception).__name__,
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise
            finally:
                self = stream_ref()
                if self is not None:
                    if hasattr(self, "opik_tracked_instance"):
                        delattr(self, "opik_tracked_instance")
                    finalizer: Optional[weakref.finalize] = self.__dict__.get(
                        "opik_finalizer"
                    )
                    if finalizer is not None:
                        finalizer.detach()
                    output = (
                        self.opik_generations_aggregator(state["items"])
                        if error_info is None
                        else None
                    )
                    _finish_stream(
                        state,
                        output=output,
                        error_info=error_info,
                        span_to_end=self.span_to_end,
                        trace_to_end=self.trace_to_end,
                        finally_callback=self.opik_finally_callback,
                    )

        def _events_for(self: Any) -> AsyncIterator[Any]:
            events = self.__dict__.get("opik_events")
            if events is None:
                events = _tracked_aiter(weakref.ref(self))
                self.opik_events = events
            return events

        def __aiter__(self: Any) -> AsyncIterator[Any]:
            if "opik_events" not in self.__dict__ and not hasattr(
                self, "opik_tracked_instance"
            ):
                return original_aiter(self) if original_aiter is not None else self
            return _AsyncIteratorProxy(self, _events_for(self))

        async def __anext__(self: Any) -> Any:
            if "opik_events" not in self.__dict__ and not hasattr(
                self, "opik_tracked_instance"
            ):
                return await original_anext(self)
            return await _events_for(self).__anext__()

        stream_cls.__aiter__ = __aiter__
        stream_cls.__anext__ = __anext__

        if original_aexit is not None:

            async def __aexit__(self: Any, *args: Any) -> Any:
                try:
                    events = self.__dict__.get("opik_events")
                    if events is not None and not events.ag_running:
                        unstarted = not self.opik_state["started"]
                        await events.aclose()
                        if unstarted:
                            _finish_unstarted_stream(self)
                    elif hasattr(self, "opik_tracked_instance"):
                        delattr(self, "opik_tracked_instance")
                        finalizer: Optional[weakref.finalize] = self.__dict__.get(
                            "opik_finalizer"
                        )
                        if finalizer is not None:
                            finalizer.detach()
                        _end_abandoned_stream(
                            self.opik_state,
                            self.span_to_end,
                            self.trace_to_end,
                            self.opik_generations_aggregator,
                            self.opik_finally_callback,
                        )
                finally:
                    result = await original_aexit(self, *args)
                return result

            stream_cls.__aexit__ = __aexit__


def patch_sync_event_stream(
    stream: Any,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Any:
    """Patch a sync event stream returned by ``client.chat.stream(...)``.

    Covers ``for event in stream:``, ``next(stream)``, ``with stream as s:``,
    and streams dropped before they finish.
    """
    _ensure_sync_class_patched(type(stream))

    state: Dict[str, Any] = {"items": [], "finished": False, "started": False}
    finalizer = weakref.finalize(
        stream,
        _end_abandoned_stream,
        state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback
    stream.opik_state = state
    stream.opik_finalizer = finalizer

    return stream


def patch_async_event_stream(
    stream: Any,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Any:
    """Patch an async event stream returned by ``client.chat.stream_async(...)``."""
    _ensure_async_class_patched(type(stream))

    state: Dict[str, Any] = {"items": [], "finished": False, "started": False}
    finalizer = weakref.finalize(
        stream,
        _end_abandoned_stream,
        state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback
    stream.opik_state = state
    stream.opik_finalizer = finalizer

    return stream
