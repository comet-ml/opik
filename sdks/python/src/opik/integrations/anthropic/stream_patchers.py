import anthropic
import inspect
import logging
import functools
from typing import (
    Dict,
    List,
    Optional,
    Callable,
    Iterator,
    AsyncIterator,
    Any,
)
from opik.types import ErrorInfoDict
from opik.api_objects import trace, span
from opik.decorator import generator_wrappers, error_info_collector

from anthropic.lib.streaming import _messages

LOGGER = logging.getLogger(__name__)

_ACCUMULATE_EVENT_ACCEPTS_JSON_BUFS = (
    "json_bufs" in inspect.signature(_messages.accumulate_event).parameters
)
_ACCUMULATION_FAILED = object()


def _accumulate_event(
    event: Any, current_snapshot: Any, json_bufs: Dict[int, bytes]
) -> Any:
    # Since anthropic 1.5.0 the caller owns the buffer that partial tool input JSON
    # is accumulated into, and passing it is mandatory.
    if _ACCUMULATE_EVENT_ACCEPTS_JSON_BUFS:
        return _messages.accumulate_event(
            event=event,
            current_snapshot=current_snapshot,
            json_bufs=json_bufs,
        )

    return _messages.accumulate_event(event=event, current_snapshot=current_snapshot)


def _try_accumulate_event(
    event: Any, current_snapshot: Any, json_bufs: Dict[int, bytes]
) -> Any:
    try:
        return _accumulate_event(
            event=event,
            current_snapshot=current_snapshot,
            json_bufs=json_bufs,
        )
    except Exception as exception:
        LOGGER.error(
            "Failed to parse anthropic Stream content. %s",
            str(exception),
            exc_info=True,
        )
        return _ACCUMULATION_FAILED


original_stream_iter_method = anthropic.Stream.__iter__
original_async_stream_aiter_method = anthropic.AsyncStream.__aiter__
original_stream_next_method = anthropic.Stream.__next__
original_async_stream_anext_method = anthropic.AsyncStream.__anext__
original_stream_close_method = anthropic.Stream.close
original_async_stream_close_method = anthropic.AsyncStream.close

original_message_stream_iter_method = anthropic.MessageStream.__iter__
original_async_message_stream_aiter_method = anthropic.AsyncMessageStream.__aiter__

original_message_stream_manager_enter_method = anthropic.MessageStreamManager.__enter__
original_async_message_stream_manager_aenter_method = (
    anthropic.AsyncMessageStreamManager.__aenter__
)

try:
    from anthropic.lib.streaming._beta_messages import (
        BetaAsyncMessageStream,
        BetaAsyncMessageStreamManager,
        BetaMessageStream,
        BetaMessageStreamManager,
    )

    original_beta_message_stream_iter_method = BetaMessageStream.__iter__
    original_beta_async_message_stream_aiter_method = BetaAsyncMessageStream.__aiter__
    original_beta_message_stream_manager_enter_method = (
        BetaMessageStreamManager.__enter__
    )
    original_beta_async_message_stream_manager_aenter_method = (
        BetaAsyncMessageStreamManager.__aenter__
    )
except ImportError:
    LOGGER.debug(
        "Anthropic beta streaming module not available; beta stream patching disabled."
    )
    BetaMessageStream = None  # type: ignore[assignment,misc]
    BetaAsyncMessageStream = None  # type: ignore[assignment,misc]
    BetaMessageStreamManager = None  # type: ignore[assignment,misc]
    BetaAsyncMessageStreamManager = None  # type: ignore[assignment,misc]
    original_beta_message_stream_iter_method = None
    original_beta_async_message_stream_aiter_method = None
    original_beta_message_stream_manager_enter_method = None
    original_beta_async_message_stream_manager_aenter_method = None


def _aggregate_stream_events(events: List[Any]) -> Any:
    accumulated_message = None
    json_bufs: Dict[int, bytes] = {}
    for event in events:
        accumulated_message = _try_accumulate_event(
            event=event,
            current_snapshot=accumulated_message,
            json_bufs=json_bufs,
        )
        if accumulated_message is _ACCUMULATION_FAILED:
            return None
    return accumulated_message


def _shared_iter(tracked_iter: Callable) -> Callable:
    # Reuse the generator next() started. A plain for loop gets its own, so an
    # early break still ends the span at once instead of waiting for the GC.
    def __iter__(self: anthropic.Stream) -> Iterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_iter(self)

    return __iter__


def _shared_aiter(tracked_aiter: Callable) -> Callable:
    def __aiter__(self: anthropic.AsyncStream) -> AsyncIterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_aiter(self)

    return __aiter__


def _Stream__next__(self: anthropic.Stream) -> Any:
    # next() skips __iter__, so keep one tracked generator on the stream for it.
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return original_stream_next_method(self)
        self.opik_events = iter(self)
    return next(self.opik_events)


async def _AsyncStream__anext__(self: anthropic.AsyncStream) -> Any:
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return await original_async_stream_anext_method(self)
        self.opik_events = self.__aiter__()
    return await self.opik_events.__anext__()


def _Stream_close(self: anthropic.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far. If a
    # read is in progress elsewhere, it fails on the closed response and ends it.
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.gi_running:
            events.close()
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: anthropic.AsyncStream) -> None:
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.ag_running:
            await events.aclose()
    finally:
        await original_async_stream_close_method(self)


def patch_sync_stream(
    stream: anthropic.Stream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> anthropic.Stream:
    """
    Used in the following cases
    ```
    stream = client.messages.create(stream=True)
    for event in stream:
        print(event)
    ```
    """

    def Stream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(
            self: anthropic.Stream,
        ) -> Iterator[Any]:
            try:
                accumulated_message = None
                json_bufs: Dict[int, bytes] = {}
                error_info: Optional[ErrorInfoDict] = None

                for item in dunder_iter_func(self):
                    # Snapshot the event before yielding so later mutations
                    # (e.g. event.delta.text in a for-loop body) cannot change
                    # the span output.
                    if accumulated_message is not _ACCUMULATION_FAILED:
                        accumulated_message = _try_accumulate_event(
                            event=item,
                            current_snapshot=accumulated_message,
                            json_bufs=json_bufs,
                        )
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.Stream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    output = (
                        accumulated_message
                        if error_info is None
                        and accumulated_message is not _ACCUMULATION_FAILED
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

    anthropic.Stream.__iter__ = _shared_iter(
        Stream__iter__decorator(original_stream_iter_method)
    )
    anthropic.Stream.__next__ = _Stream__next__
    anthropic.Stream.close = _Stream_close

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = _aggregate_stream_events
    stream.opik_finally_callback = finally_callback

    return stream


def patch_async_stream(
    stream: anthropic.AsyncStream,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> anthropic.Stream:
    """
    Used in the following cases
    ```
    astream = async_client.messages.create(stream=True)
    async for event in astream:
        print(event)
    ```
    """

    def AsyncStream__aiter__decorator(dunder_aiter_func: Callable) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(
            self: anthropic.AsyncStream,
        ) -> AsyncIterator[Any]:
            try:
                accumulated_message = None
                json_bufs: Dict[int, bytes] = {}
                error_info: Optional[ErrorInfoDict] = None

                async for item in dunder_aiter_func(self):
                    # Snapshot the event before yielding so later mutations
                    # (e.g. event.delta.text in a for-loop body) cannot change
                    # the span output.
                    if accumulated_message is not _ACCUMULATION_FAILED:
                        accumulated_message = _try_accumulate_event(
                            event=item,
                            current_snapshot=accumulated_message,
                            json_bufs=json_bufs,
                        )
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.AsyncStream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    output = (
                        accumulated_message
                        if error_info is None
                        and accumulated_message is not _ACCUMULATION_FAILED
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

    anthropic.AsyncStream.__aiter__ = _shared_aiter(
        AsyncStream__aiter__decorator(original_async_stream_aiter_method)
    )
    anthropic.AsyncStream.__anext__ = _AsyncStream__anext__
    anthropic.AsyncStream.close = _AsyncStream_close

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    stream.opik_generations_aggregator = _aggregate_stream_events
    stream.opik_finally_callback = finally_callback

    return stream


def patch_sync_message_stream_manager(
    message_stream_manager: anthropic.MessageStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> anthropic.MessageStreamManager:
    """
    User flow that caused this non-trivial patching:

    ```
    stream_manager = anthropic_client.messages.stream(...)

    with stream_manager as stream:
        for event in stream:
            print(event)

        stream.get_final_message()
    ```

    `stream` method returns an object (stream_manager), that creates a MessageStream object in the context
    manager. MessageStream class has it's own public API (e.g. get_final_message), so we can't replace it with our generator.
    We need to patch __iter__ method of MessageStream, so that when it returns a generator object, we
    wrap it.

    In addition, its possible that generator is used multiple times. We are making sure, that we execute our
    logging logic only once.
    """

    def MessageStream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(
            self: anthropic.MessageStream,
        ) -> Iterator[anthropic.MessageStreamEvent]:
            has_received_event = False
            try:
                error_info: Optional[ErrorInfoDict] = None
                for item in dunder_iter_func(self):
                    has_received_event = True
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.MessageStream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    accumulated_output = (
                        self.current_message_snapshot
                        if error_info is None and has_received_event
                        else None
                    )
                    finally_callback(
                        output=accumulated_output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    def MessageStreamManager__enter__decorator(dunder_enter_func: Callable) -> Callable:
        @functools.wraps(dunder_enter_func)
        def wrapper(self: anthropic.MessageStreamManager) -> anthropic.MessageStream:
            result: anthropic.MessageStream = dunder_enter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                result.opik_tracked_instance = True
                result.span_to_end = self.span_to_end
                result.trace_to_end = self.trace_to_end

            return result

        return wrapper

    # We are decorating class methods instead of instance methods because
    # python interpreter often (if not always) looks for dunder methods for in classes, not instances, by .
    # Decorating an instance method will not work, original method will always be called.
    anthropic.MessageStreamManager.__enter__ = MessageStreamManager__enter__decorator(
        original_message_stream_manager_enter_method
    )
    anthropic.MessageStream.__iter__ = MessageStream__iter__decorator(
        original_message_stream_iter_method
    )

    message_stream_manager.opik_tracked_instance = True
    message_stream_manager.span_to_end = span_to_end
    message_stream_manager.trace_to_end = trace_to_end

    return message_stream_manager


def patch_async_message_stream_manager(
    async_message_stream_manager: anthropic.AsyncMessageStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> anthropic.AsyncMessageStreamManager:
    """
    User flow that caused this non-trivial patching:

    ```
    async_stream_manager = async_anthropic_client.messages.stream(...)

    async with async_stream_manager as async_stream:
        async for event in async_stream:
            print(event)

        await stream.get_final_message()
    ```

    For more details see patch_sync_message_stream_manager docstring
    """

    def AsyncMessageStream__aiter__decorator(dunder_aiter_func: Callable) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(
            self: anthropic.AsyncMessageStream,
        ) -> AsyncIterator[anthropic.MessageStreamEvent]:
            has_received_event = False
            try:
                error_info: Optional[ErrorInfoDict] = None
                async for item in dunder_aiter_func(self):
                    has_received_event = True
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.AsyncMessageStream: %s",
                    str(exception),
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    accumulated_output = (
                        self.current_message_snapshot
                        if error_info is None and has_received_event
                        else None
                    )
                    finally_callback(
                        output=accumulated_output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    def AsyncMessageStreamManager__aenter__decorator(
        dunder_aenter_func: Callable,
    ) -> Callable:
        @functools.wraps(dunder_aenter_func)
        async def wrapper(
            self: anthropic.AsyncMessageStreamManager,
        ) -> anthropic.AsyncMessageStream:
            result: anthropic.AsyncMessageStream = await dunder_aenter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                result.opik_tracked_instance = True
                result.span_to_end = self.span_to_end
                result.trace_to_end = self.trace_to_end

            return result

        return wrapper

    # We are decorating class methods instead of instance methods because
    # python interpreter often (if not always) looks for dunder methods for in classes, not instances, by .
    # Decorating an instance method will not work, original method will always be called.
    anthropic.AsyncMessageStreamManager.__aenter__ = (
        AsyncMessageStreamManager__aenter__decorator(
            original_async_message_stream_manager_aenter_method
        )
    )
    anthropic.AsyncMessageStream.__aiter__ = AsyncMessageStream__aiter__decorator(
        original_async_message_stream_aiter_method
    )

    async_message_stream_manager.opik_tracked_instance = True
    async_message_stream_manager.span_to_end = span_to_end
    async_message_stream_manager.trace_to_end = trace_to_end

    return async_message_stream_manager


def patch_sync_beta_message_stream_manager(
    message_stream_manager: BetaMessageStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> BetaMessageStreamManager:
    """
    Patches `client.beta.messages.stream(...)` sync context manager.

    ```
    with client.beta.messages.stream(...) as stream:
        for event in stream:
            ...
    ```
    """

    def BetaMessageStream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(
            self: BetaMessageStream,
        ) -> Iterator[Any]:
            has_received_event = False
            try:
                error_info: Optional[ErrorInfoDict] = None
                for item in dunder_iter_func(self):
                    has_received_event = True
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.BetaMessageStream.",
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    accumulated_output = (
                        self.current_message_snapshot
                        if error_info is None and has_received_event
                        else None
                    )
                    finally_callback(
                        output=accumulated_output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    def BetaMessageStreamManager__enter__decorator(
        dunder_enter_func: Callable,
    ) -> Callable:
        @functools.wraps(dunder_enter_func)
        def wrapper(self: BetaMessageStreamManager) -> BetaMessageStream:
            result: BetaMessageStream = dunder_enter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                result.opik_tracked_instance = True
                result.span_to_end = self.span_to_end
                result.trace_to_end = self.trace_to_end

            return result

        return wrapper

    BetaMessageStreamManager.__enter__ = BetaMessageStreamManager__enter__decorator(
        original_beta_message_stream_manager_enter_method
    )
    BetaMessageStream.__iter__ = BetaMessageStream__iter__decorator(
        original_beta_message_stream_iter_method
    )

    message_stream_manager.opik_tracked_instance = True
    message_stream_manager.span_to_end = span_to_end
    message_stream_manager.trace_to_end = trace_to_end

    return message_stream_manager


def patch_async_beta_message_stream_manager(
    async_message_stream_manager: BetaAsyncMessageStreamManager,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> BetaAsyncMessageStreamManager:
    """
    Patches `client.beta.messages.stream(...)` async context manager.

    ```
    async with client.beta.messages.stream(...) as stream:
        async for event in stream:
            ...
    ```
    """

    def BetaAsyncMessageStream__aiter__decorator(
        dunder_aiter_func: Callable,
    ) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(
            self: BetaAsyncMessageStream,
        ) -> AsyncIterator[Any]:
            has_received_event = False
            try:
                error_info: Optional[ErrorInfoDict] = None
                async for item in dunder_aiter_func(self):
                    has_received_event = True
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from anthropic.BetaAsyncMessageStream.",
                    exc_info=True,
                )
                error_info = error_info_collector.collect(exception)
                raise exception
            finally:
                if hasattr(self, "opik_tracked_instance"):
                    delattr(self, "opik_tracked_instance")
                    accumulated_output = (
                        self.current_message_snapshot
                        if error_info is None and has_received_event
                        else None
                    )
                    finally_callback(
                        output=accumulated_output,
                        error_info=error_info,
                        capture_output=True,
                        generators_span_to_end=self.span_to_end,
                        generators_trace_to_end=self.trace_to_end,
                    )

        return wrapper

    def BetaAsyncMessageStreamManager__aenter__decorator(
        dunder_aenter_func: Callable,
    ) -> Callable:
        @functools.wraps(dunder_aenter_func)
        async def wrapper(
            self: BetaAsyncMessageStreamManager,
        ) -> BetaAsyncMessageStream:
            result: BetaAsyncMessageStream = await dunder_aenter_func(self)

            if hasattr(self, "opik_tracked_instance"):
                result.opik_tracked_instance = True
                result.span_to_end = self.span_to_end
                result.trace_to_end = self.trace_to_end

            return result

        return wrapper

    BetaAsyncMessageStreamManager.__aenter__ = (
        BetaAsyncMessageStreamManager__aenter__decorator(
            original_beta_async_message_stream_manager_aenter_method
        )
    )
    BetaAsyncMessageStream.__aiter__ = BetaAsyncMessageStream__aiter__decorator(
        original_beta_async_message_stream_aiter_method
    )

    async_message_stream_manager.opik_tracked_instance = True
    async_message_stream_manager.span_to_end = span_to_end
    async_message_stream_manager.trace_to_end = trace_to_end

    return async_message_stream_manager
