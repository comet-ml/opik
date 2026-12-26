import logging
from typing import (
    Any,
    Iterator,
    AsyncIterator,
    List,
    Optional,
    Callable,
    TypeVar,
    Union,
)

from opik.types import ErrorInfoDict
from opik.api_objects import trace, span
from opik.decorator import generator_wrappers, error_info_collector
import functools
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


def _shared_iter(tracked_iter: Callable) -> Callable:
    # Reuse the generator next() started. A plain for loop gets its own, so an
    # early break still ends the span at once instead of waiting for the GC.
    def __iter__(self: openai.Stream) -> Iterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_iter(self)

    return __iter__


def _shared_aiter(tracked_aiter: Callable) -> Callable:
    def __aiter__(self: openai.AsyncStream) -> AsyncIterator[Any]:
        if "opik_events" in self.__dict__:
            return self.opik_events
        return tracked_aiter(self)

    return __aiter__


def _Stream__next__(self: openai.Stream) -> Any:
    # next() skips __iter__, so keep one tracked generator on the stream for it.
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return original_stream_next_method(self)
        self.opik_events = iter(self)
    return next(self.opik_events)


async def _AsyncStream__anext__(self: openai.AsyncStream) -> Any:
    if "opik_events" not in self.__dict__:
        if not hasattr(self, "opik_tracked_instance"):
            return await original_async_stream_anext_method(self)
        self.opik_events = self.__aiter__()
    return await self.opik_events.__anext__()


def _Stream_close(self: openai.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far. If a
    # read is in progress elsewhere, it fails on the closed response and ends it.
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.gi_running:
            events.close()
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: openai.AsyncStream) -> None:
    try:
        events = self.__dict__.get("opik_events")
        if events is not None and not events.ag_running:
            await events.aclose()
    finally:
        await original_async_stream_close_method(self)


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

    def Stream__iter__decorator(dunder_iter_func: Callable) -> Callable:
        @functools.wraps(dunder_iter_func)
        def wrapper(
            self: openai.Stream,
        ) -> Iterator[StreamItem]:
            try:
                accumulated_items: List[StreamItem] = []
                error_info: Optional[ErrorInfoDict] = None
                for item in dunder_iter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from openai.Stream: %s",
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

    openai.Stream.__iter__ = _shared_iter(
        Stream__iter__decorator(original_stream_iter_method)
    )
    openai.Stream.__next__ = _Stream__next__
    openai.Stream.close = _Stream_close

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    # Kept on the instance, not in the class-level wrapper: Chat Completions and
    # Responses streams share this class but need different aggregators, and the
    # wrapper is replaced on every call.
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback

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

    def AsyncStream__aiter__decorator(dunder_aiter_func: Callable) -> Callable:
        @functools.wraps(dunder_aiter_func)
        async def wrapper(
            self: openai.AsyncStream,
        ) -> AsyncIterator[StreamItem]:
            try:
                accumulated_items: List[StreamItem] = []
                error_info: Optional[ErrorInfoDict] = None

                async for item in dunder_aiter_func(self):
                    accumulated_items.append(item)
                    yield item
            except Exception as exception:
                LOGGER.debug(
                    "Exception raised from openai.AsyncStream: %s",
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

    openai.AsyncStream.__aiter__ = _shared_aiter(
        AsyncStream__aiter__decorator(original_async_stream_aiter_method)
    )
    openai.AsyncStream.__anext__ = _AsyncStream__anext__
    openai.AsyncStream.close = _AsyncStream_close

    stream.opik_tracked_instance = True
    stream.span_to_end = span_to_end
    stream.trace_to_end = trace_to_end
    # Kept on the instance, not in the class-level wrapper: Chat Completions and
    # Responses streams share this class but need different aggregators, and the
    # wrapper is replaced on every call.
    stream.opik_generations_aggregator = generations_aggregator
    stream.opik_finally_callback = finally_callback

    return stream


def _finish_failed_stream_manager(
    manager: Union[
        openai.lib.streaming.chat.ChatCompletionStreamManager,
        openai.lib.streaming.chat.AsyncChatCompletionStreamManager,
    ],
    exception: BaseException,
) -> None:
    # The request is sent when the manager is entered. If that fails there is no
    # stream to iterate, so nothing else would end the span.
    if not hasattr(manager, "opik_tracked_instance"):
        return

    delattr(manager, "opik_tracked_instance")
    LOGGER.debug(
        "Exception raised entering %s: %s",
        type(manager).__name__,
        str(exception),
        exc_info=True,
    )
    manager.opik_finally_callback(
        output=None,
        error_info=error_info_collector.collect(exception),
        capture_output=True,
        generators_span_to_end=manager.span_to_end,
        generators_trace_to_end=manager.trace_to_end,
    )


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
            try:
                chat_completion_stream = enter_func(self)
            except BaseException as exception:
                _finish_failed_stream_manager(self, exception)
                raise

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
            try:
                async_chat_completion_stream = await aenter_func(self)
            except BaseException as exception:
                _finish_failed_stream_manager(self, exception)
                raise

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
