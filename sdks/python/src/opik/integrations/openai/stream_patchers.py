import functools
import logging
import weakref
from typing import (
    Any,
    Iterator,
    AsyncIterator,
    List,
    Optional,
    Callable,
    Dict,
    Protocol,
    TypedDict,
    TypeVar,
    Union,
)

from opik.types import ErrorInfoDict
from opik.api_objects import trace, span
from opik.decorator import generator_wrappers, error_info_collector
import openai
import openai.lib.streaming.chat


LOGGER = logging.getLogger(__name__)

# Raw low-level stream methods
original_stream_iter_method = openai.Stream.__iter__
original_async_stream_aiter_method = openai.AsyncStream.__aiter__
original_stream_next_method = openai.Stream.__next__
original_async_stream_anext_method = openai.AsyncStream.__anext__
original_stream_close_method = openai.Stream.close
original_async_stream_close_method = openai.AsyncStream.close

# Stream manager (factory object) methods
original_chat_completion_stream_manager_enter_method = (
    openai.lib.streaming.chat.ChatCompletionStreamManager.__enter__
)
original_async_chat_completion_stream_manager_aenter_method = (
    openai.lib.streaming.chat.AsyncChatCompletionStreamManager.__aenter__
)

StreamItem = TypeVar("StreamItem")
AggregatedResult = TypeVar("AggregatedResult")


class _StreamState(TypedDict):
    items: List[Any]
    finished: bool
    started: bool


class _TrackedStream(Protocol):
    # Attributes that the patchers attach to an ``openai.Stream``/``AsyncStream``.
    # Declared here so a misspelled attribute or state key is a type error.
    __dict__: Dict[str, Any]
    opik_state: _StreamState
    opik_tracked_instance: bool
    opik_events: Any
    opik_loop_events: List["weakref.ReferenceType[Any]"]
    opik_finalizer: "weakref.finalize"
    span_to_end: span.SpanData
    trace_to_end: Optional[trace.TraceData]
    opik_generations_aggregator: Callable[[List[Any]], Optional[Any]]
    opik_finally_callback: generator_wrappers.FinishGeneratorCallback


_Stream = Union[openai.Stream, openai.AsyncStream, _TrackedStream]


def _new_state() -> _StreamState:
    return {"items": [], "finished": False, "started": False}


def _finish(
    state: _StreamState,
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    # One-shot: the finalizer and the generator's `finally` can both get here
    # for the same stream, and only the first one may end the span.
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
    state: _StreamState,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    """End the span of a stream that is collected before it finishes.

    The tracked generator's ``finally`` only runs once the generator has
    started, and a stream that is never iterated never starts it. The span is
    already popped from the decorator when the stream is returned, so a stream
    that is created and then dropped would leave it open for good. The
    finalizer is registered on the stream itself with ``weakref.finalize``.

    Stopping early is not an error, so whatever was read is aggregated and
    reported without one. A stream that was never read has no output.
    """
    items = state["items"]
    _finish(
        state,
        output=generations_aggregator(items) if items else None,
        error_info=None,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        finally_callback=finally_callback,
    )


def _is_tracked(stream: _Stream) -> bool:
    # ``opik_events`` stays set after the span ended, so a later ``next()``
    # still sees the exhausted generator instead of the raw stream.
    return hasattr(stream, "opik_tracked_instance") or "opik_events" in stream.__dict__


def _detach_finalizer(stream: _Stream) -> None:
    if hasattr(stream, "opik_tracked_instance"):
        delattr(stream, "opik_tracked_instance")
    finalizer: Optional[weakref.finalize] = stream.__dict__.get("opik_finalizer")
    if finalizer is not None:
        finalizer.detach()


def _remember_loop_events(stream: _Stream, events: Any) -> None:
    # A plain for/async for loop gets its own generator, which is not stored on
    # the stream so that an early break releases it. Keep only a weak reference,
    # so close() can still tell whether that generator is blocked in a read.
    refs = stream.__dict__.setdefault("opik_loop_events", [])
    refs[:] = [ref for ref in refs if ref() is not None]
    refs.append(weakref.ref(events))


def _loop_read_in_progress(stream: _Stream, running_attr: str) -> bool:
    for ref in stream.__dict__.get("opik_loop_events", []):
        events = ref()
        if events is not None and getattr(events, running_attr):
            return True
    return False


def _finish_unstarted_stream(stream: _Stream) -> None:
    # Closing a generator that never started does not run its ``finally``.
    state: Optional[_StreamState] = stream.__dict__.get("opik_state")
    if state is None or state["finished"]:
        return
    _detach_finalizer(stream)
    _end_abandoned_stream(
        state,
        stream.span_to_end,
        stream.trace_to_end,
        stream.opik_generations_aggregator,
        stream.opik_finally_callback,
    )


def _make_sync_events(
    stream: _Stream, original_next: Callable[[Any], Any]
) -> Iterator[Any]:
    # The generator keeps only a weak reference to the stream. ``next()`` stores
    # it on the stream, and a strong reference back would make a cycle, so a
    # stream read with next() and dropped would survive until cyclic GC runs.
    stream_ref = weakref.ref(stream)
    state: _StreamState = stream.opik_state
    span_to_end = stream.span_to_end
    trace_to_end = stream.trace_to_end
    generations_aggregator = stream.opik_generations_aggregator
    finally_callback = stream.opik_finally_callback

    def events() -> Iterator[Any]:
        error_info: Optional[ErrorInfoDict] = None
        current = stream_ref()
        if current is None:
            return
        state["started"] = True
        try:
            while True:
                try:
                    item = original_next(current)
                except StopIteration:
                    break
                state["items"].append(item)
                # Drop strong references before suspending.
                del current
                del item
                yield state["items"][-1]
                current = stream_ref()
                if current is None:
                    return
        except GeneratorExit:
            raise
        except Exception as exception:
            LOGGER.debug(
                "Exception raised from openai.Stream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        finally:
            current = stream_ref()
            if current is not None:
                _detach_finalizer(current)
            del current
            output = (
                generations_aggregator(state["items"]) if error_info is None else None
            )
            _finish(
                state,
                output=output,
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
            )

    return events()


def _make_async_events(
    stream: _Stream, original_anext: Callable[[Any], Any]
) -> AsyncIterator[Any]:
    stream_ref = weakref.ref(stream)
    state: _StreamState = stream.opik_state
    span_to_end = stream.span_to_end
    trace_to_end = stream.trace_to_end
    generations_aggregator = stream.opik_generations_aggregator
    finally_callback = stream.opik_finally_callback

    async def events() -> AsyncIterator[Any]:
        error_info: Optional[ErrorInfoDict] = None
        current = stream_ref()
        if current is None:
            return
        state["started"] = True
        try:
            while True:
                try:
                    item = await original_anext(current)
                except StopAsyncIteration:
                    break
                state["items"].append(item)
                # Drop strong references before suspending.
                del current
                del item
                yield state["items"][-1]
                current = stream_ref()
                if current is None:
                    return
        except GeneratorExit:
            raise
        except Exception as exception:
            LOGGER.debug(
                "Exception raised from openai.AsyncStream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        finally:
            current = stream_ref()
            if current is not None:
                _detach_finalizer(current)
            del current
            output = (
                generations_aggregator(state["items"]) if error_info is None else None
            )
            _finish(
                state,
                output=output,
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
            )

    return events()


# Iterators returned to callers. The proxy holds the stream strongly, so a
# temporary stream stays alive while a for loop reads it, while the tracked
# generator itself keeps only a weak reference.
class _SyncIteratorProxy:
    def __init__(self, stream: _Stream, events: Iterator[Any]) -> None:
        self._stream = stream
        self._events = events

    def __iter__(self) -> "_SyncIteratorProxy":
        return self

    def __next__(self) -> Any:
        return next(self._events)

    def close(self) -> None:
        started = self._stream.opik_state["started"]
        self._events.close()  # type: ignore[attr-defined]
        if not started:
            _finish_unstarted_stream(self._stream)


class _AsyncIteratorProxy:
    def __init__(self, stream: _Stream, events: AsyncIterator[Any]) -> None:
        self._stream = stream
        self._events = events

    def __aiter__(self) -> "_AsyncIteratorProxy":
        return self

    async def __anext__(self) -> Any:
        return await self._events.__anext__()

    async def aclose(self) -> None:
        started = self._stream.opik_state["started"]
        await self._events.aclose()  # type: ignore[attr-defined]
        if not started:
            _finish_unstarted_stream(self._stream)


def _sync_events_for_next(stream: _Stream) -> Iterator[Any]:
    events = stream.__dict__.get("opik_events")
    if events is None:
        events = _make_sync_events(stream, original_stream_next_method)
        stream.opik_events = events
    return events


def _async_events_for_next(stream: _Stream) -> AsyncIterator[Any]:
    events = stream.__dict__.get("opik_events")
    if events is None:
        events = _make_async_events(stream, original_async_stream_anext_method)
        stream.opik_events = events
    return events


def _Stream__iter__(self: openai.Stream) -> Iterator[Any]:
    if not _is_tracked(self):
        return original_stream_iter_method(self)
    # Reuse the generator next() started. A plain for loop gets its own, not
    # stored on the stream, so an early break releases it and ends the span.
    events = self.__dict__.get("opik_events")
    if events is None:
        events = _make_sync_events(self, original_stream_next_method)
        _remember_loop_events(self, events)
    return _SyncIteratorProxy(self, events)


def _AsyncStream__aiter__(self: openai.AsyncStream) -> AsyncIterator[Any]:
    if not _is_tracked(self):
        return original_async_stream_aiter_method(self)
    events = self.__dict__.get("opik_events")
    if events is None:
        events = _make_async_events(self, original_async_stream_anext_method)
        _remember_loop_events(self, events)
    return _AsyncIteratorProxy(self, events)


def _Stream__next__(self: openai.Stream) -> Any:
    # next() skips __iter__, so keep one tracked generator on the stream for it.
    if not _is_tracked(self):
        return original_stream_next_method(self)
    return next(_sync_events_for_next(self))


async def _AsyncStream__anext__(self: openai.AsyncStream) -> Any:
    if not _is_tracked(self):
        return await original_async_stream_anext_method(self)
    return await _async_events_for_next(self).__anext__()


def _Stream_close(self: openai.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far. If a
    # read is in progress elsewhere, it fails on the closed response and ends it.
    try:
        if _is_tracked(self) and not _loop_read_in_progress(self, "gi_running"):
            # A for loop blocked in a read owns a generator that is not stored
            # here. Leave the span to it: the read fails on the closed response
            # and its ``finally`` ends the span with that error.
            events = self.__dict__.get("opik_events")
            if events is None:
                _finish_unstarted_stream(self)
            elif not events.gi_running:
                started = self.opik_state["started"]
                events.close()
                if not started:
                    _finish_unstarted_stream(self)
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: openai.AsyncStream) -> None:
    try:
        if _is_tracked(self) and not _loop_read_in_progress(self, "ag_running"):
            # Same as the sync close above: an async for loop blocked in a read
            # ends the span itself once the read fails on the closed response.
            events = self.__dict__.get("opik_events")
            if events is None:
                _finish_unstarted_stream(self)
            elif not events.ag_running:
                started = self.opik_state["started"]
                await events.aclose()
                if not started:
                    _finish_unstarted_stream(self)
    finally:
        await original_async_stream_close_method(self)


def _attach_finalizer(
    stream: _Stream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    state = _new_state()
    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    # Kept on the instance, not in the class-level wrapper: Chat Completions and
    # Responses streams share this class but need different aggregators, and the
    # wrapper is replaced on every call.
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback
    stream.opik_state = state
    stream.opik_finalizer = weakref.finalize(
        stream,
        _end_abandoned_stream,
        state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )


def patch_sync_stream(
    stream: openai.Stream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> openai.Stream:
    """
    Used in the following cases
    ```
    stream = client.messages.create(stream=True)
    for event in stream:
        print(event)
    ```

    """
    openai.Stream.__iter__ = _Stream__iter__
    openai.Stream.__next__ = _Stream__next__
    openai.Stream.close = _Stream_close

    _attach_finalizer(
        stream, span_to_end, trace_to_end, generations_aggregator, finally_callback
    )
    return stream


def patch_async_stream(
    stream: openai.AsyncStream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> openai.Stream:
    """
    Used in the following cases
    ```
    astream = async_client.messages.create(stream=True)
    async for event in astream:
        print(event)
    ```
    """
    openai.AsyncStream.__aiter__ = _AsyncStream__aiter__
    openai.AsyncStream.__anext__ = _AsyncStream__anext__
    openai.AsyncStream.close = _AsyncStream_close

    _attach_finalizer(
        stream, span_to_end, trace_to_end, generations_aggregator, finally_callback
    )
    return stream


def patch_sync_chat_completion_stream_manager(
    chat_completion_stream_manager: openai.lib.streaming.chat.ChatCompletionStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> openai.lib.streaming.chat.ChatCompletionStreamManager:
    """
    User flow that caused this non-trivial patching:

    ```
    stream_manager = openai_client.chat.completions.create(stream=True)

    with stream_manager as stream:
        for event in stream:
            print(event)
    ```

    `create` method with stream=True returns a stream_manager object that creates a Stream object in the context
    manager. We need to patch the __enter__ method to return our patched stream.
    """

    def ChatCompletionStreamManager__enter__decorator(enter_func: Callable) -> Callable:
        @functools.wraps(enter_func)
        def wrapper(
            self: openai.lib.streaming.chat.ChatCompletionStreamManager,
        ) -> openai.lib.streaming.chat.ChatCompletionStream:
            chat_completion_stream = enter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                delattr(self, "opik_tracked_instance")
                chat_completion_stream._raw_stream = patch_sync_stream(
                    stream=chat_completion_stream._raw_stream,
                    span_to_end=self.span_to_end,
                    trace_to_end=self.trace_to_end,
                    generations_aggregator=self.opik_generations_aggregator,
                    finally_callback=self.opik_finally_callback,
                )

            return chat_completion_stream

        return wrapper

    # Replace the original __enter__ method with our decorated version
    openai.lib.streaming.chat.ChatCompletionStreamManager.__enter__ = (
        ChatCompletionStreamManager__enter__decorator(
            original_chat_completion_stream_manager_enter_method
        )
    )

    # Kept on the instance, not in the class-level wrapper: the wrapper stays in
    # place for every stream manager entered later, including untracked ones.
    chat_completion_stream_manager.opik_tracked_instance = True
    chat_completion_stream_manager.span_to_end = span_to_end
    chat_completion_stream_manager.trace_to_end = trace_to_end
    chat_completion_stream_manager.opik_generations_aggregator = generations_aggregator
    chat_completion_stream_manager.opik_finally_callback = finally_callback

    return chat_completion_stream_manager


def patch_async_chat_completion_stream_manager(
    async_chat_completion_stream_manager: openai.lib.streaming.chat.AsyncChatCompletionStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[StreamItem]], Optional[AggregatedResult]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> openai.lib.streaming.chat.AsyncChatCompletionStreamManager:
    """
    User flow that caused this non-trivial patching:

    ```
    async_stream_manager = openai_client.chat.completions.create(stream=True)

    async with async_stream_manager as async_stream:
        async for event in async_stream:
            print(event)
    ```

    For more details see patch_sync_message_stream_manager docstring
    """

    def AsyncChatCompletionStreamManager__aenter__decorator(
        aenter_func: Callable,
    ) -> Callable:
        @functools.wraps(aenter_func)
        async def wrapper(
            self: openai.lib.streaming.chat.AsyncChatCompletionStreamManager,
        ) -> openai.lib.streaming.chat.AsyncChatCompletionStream:
            async_chat_completion_stream = await aenter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                delattr(self, "opik_tracked_instance")
                async_chat_completion_stream._raw_stream = patch_async_stream(
                    stream=async_chat_completion_stream._raw_stream,
                    span_to_end=self.span_to_end,
                    trace_to_end=self.trace_to_end,
                    generations_aggregator=self.opik_generations_aggregator,
                    finally_callback=self.opik_finally_callback,
                )

            return async_chat_completion_stream

        return wrapper

    openai.lib.streaming.chat.AsyncChatCompletionStreamManager.__aenter__ = (
        AsyncChatCompletionStreamManager__aenter__decorator(
            original_async_chat_completion_stream_manager_aenter_method
        )
    )

    # Kept on the instance for the same reason as in the sync version above.
    async_chat_completion_stream_manager.opik_tracked_instance = True
    async_chat_completion_stream_manager.span_to_end = span_to_end
    async_chat_completion_stream_manager.trace_to_end = trace_to_end
    async_chat_completion_stream_manager.opik_generations_aggregator = (
        generations_aggregator
    )
    async_chat_completion_stream_manager.opik_finally_callback = finally_callback

    return async_chat_completion_stream_manager
