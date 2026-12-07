import logging
from typing import Any, Iterator, AsyncIterator, List, Optional, Callable, TypeVar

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
    # One tracked generator per stream, so next() and a later for loop share it.
    def __iter__(self: openai.Stream) -> Iterator[Any]:
        if not hasattr(self, "opik_tracked_instance"):
            return tracked_iter(self)
        if "opik_events" not in self.__dict__:
            self.opik_events = tracked_iter(self)
        return self.opik_events

    return __iter__


def _shared_aiter(tracked_aiter: Callable) -> Callable:
    def __aiter__(self: openai.AsyncStream) -> AsyncIterator[Any]:
        if not hasattr(self, "opik_tracked_instance"):
            return tracked_aiter(self)
        if "opik_events" not in self.__dict__:
            self.opik_events = tracked_aiter(self)
        return self.opik_events

    return __aiter__


def _Stream__next__(self: openai.Stream) -> Any:
    # next() skips __iter__, so read from the tracked generator a for loop gets.
    if (
        not hasattr(self, "opik_tracked_instance")
        and "opik_events" not in self.__dict__
    ):
        return original_stream_next_method(self)
    return next(iter(self))


async def _AsyncStream__anext__(self: openai.AsyncStream) -> Any:
    if (
        not hasattr(self, "opik_tracked_instance")
        and "opik_events" not in self.__dict__
    ):
        return await original_async_stream_anext_method(self)
    return await self.__aiter__().__anext__()


def _Stream_close(self: openai.Stream) -> None:
    # Closing the tracked generator ends the span with what was read so far.
    try:
        if "opik_events" in self.__dict__:
            self.opik_events.close()
    finally:
        original_stream_close_method(self)


async def _AsyncStream_close(self: openai.AsyncStream) -> None:
    try:
        if "opik_events" in self.__dict__:
            await self.opik_events.aclose()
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

            chat_completion_stream._raw_stream = patch_sync_stream(
                stream=chat_completion_stream._raw_stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                generations_aggregator=generations_aggregator,
                finally_callback=finally_callback,
            )

            return chat_completion_stream

        return wrapper

    # Replace the original __enter__ method with our decorated version
    openai.lib.streaming.chat.ChatCompletionStreamManager.__enter__ = (
        ChatCompletionStreamManager__enter__decorator(
            original_chat_completion_stream_manager_enter_method
        )
    )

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

            async_chat_completion_stream._raw_stream = patch_async_stream(
                stream=async_chat_completion_stream._raw_stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                generations_aggregator=generations_aggregator,
                finally_callback=finally_callback,
            )

            return async_chat_completion_stream

        return wrapper

    openai.lib.streaming.chat.AsyncChatCompletionStreamManager.__aenter__ = (
        AsyncChatCompletionStreamManager__aenter__decorator(
            original_async_chat_completion_stream_manager_aenter_method
        )
    )

    return async_chat_completion_stream_manager
