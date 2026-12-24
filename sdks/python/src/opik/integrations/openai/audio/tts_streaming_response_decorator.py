"""
Decorator for OpenAI TTS streaming response API calls
(audio.speech.with_streaming_response.create).

The with_streaming_response variant returns a context manager yielding an httpx
streaming response that users iterate over for audio chunks. This decorator
wraps the returned context manager so the span stays open until the context
manager exits (or fails on entry), capturing response headers and errors
without buffering the audio stream.
"""

import logging
import weakref
from types import TracebackType
from typing import (
    Any,
    Callable,
    Dict,
    List,
    Optional,
    Tuple,
    Type,
)

from typing_extensions import override

import opik.dict_utils as dict_utils
from opik.api_objects import span, trace
from opik.decorator import (
    arguments_helpers,
    base_track_decorator,
    error_info_collector,
    generator_wrappers,
)
from opik.integrations import _credential_arguments
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)

# Same input keys as the sync decorator
TTS_CREATE_KWARGS_KEYS_TO_LOG_AS_INPUTS = [
    "input",
    "voice",
    "response_format",
    "speed",
    "instructions",
]


class _StreamingResponseSpanState:
    def __init__(
        self,
        span_to_end: span.SpanData,
        trace_to_end: Optional[trace.TraceData],
        capture_output: bool,
        finally_callback: generator_wrappers.FinishGeneratorCallback,
    ) -> None:
        self.span_to_end = span_to_end
        self.trace_to_end = trace_to_end
        self.capture_output = capture_output
        self.finally_callback = finally_callback
        self.finished = False


def _finish_span(
    state: _StreamingResponseSpanState,
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
) -> None:
    if state.finished:
        return
    state.finished = True
    state.finally_callback(
        output=output,
        error_info=error_info,
        capture_output=state.capture_output,
        generators_span_to_end=state.span_to_end,
        generators_trace_to_end=state.trace_to_end,
    )


def _collect_exit_error_info(
    exc_type: Optional[Type[BaseException]],
    exc_val: Optional[BaseException],
    suppress: Any,
) -> Optional[ErrorInfoDict]:
    if suppress:
        return None
    if isinstance(exc_val, BaseException):
        return error_info_collector.collect(exc_val)
    if exc_type is not None:
        return error_info_collector.collect(exc_type())
    return None


class _TrackedSyncStreamingResponseManager:
    """Sync context manager proxy keeping the TTS span open until exit."""

    def __init__(
        self,
        manager: Any,
        state: _StreamingResponseSpanState,
    ) -> None:
        self._manager = manager
        self._state = state
        self._response: Any = None
        self._finalizer = weakref.finalize(self, _finish_span, state, None, None)

    def _finish(
        self,
        output: Optional[Any],
        error_info: Optional[ErrorInfoDict],
    ) -> None:
        self._finalizer.detach()
        _finish_span(self._state, output=output, error_info=error_info)

    def __enter__(self) -> Any:
        try:
            self._response = self._manager.__enter__()
        except BaseException as exception:
            LOGGER.debug(
                "Exception raised entering TTS streaming response: %s",
                str(exception),
                exc_info=True,
            )
            self._finish(
                output=None,
                error_info=error_info_collector.collect(exception),
            )
            raise
        return self._response

    def __exit__(
        self,
        exc_type: Optional[Type[BaseException]],
        exc_val: Optional[BaseException],
        exc_tb: Optional[TracebackType],
    ) -> Any:
        try:
            suppress = self._manager.__exit__(exc_type, exc_val, exc_tb)
        except BaseException as exit_exception:
            LOGGER.debug(
                "Exception raised exiting TTS streaming response: %s",
                str(exit_exception),
                exc_info=True,
            )
            self._finish(
                output=None,
                error_info=error_info_collector.collect(exit_exception),
            )
            raise

        error_info = _collect_exit_error_info(exc_type, exc_val, suppress)
        self._finish(
            output=self._response if error_info is None else None,
            error_info=error_info,
        )
        return suppress

    def __getattr__(self, name: str) -> Any:
        return getattr(self._manager, name)


class _TrackedAsyncStreamingResponseManager:
    """Async context manager proxy keeping the TTS span open until exit."""

    def __init__(
        self,
        manager: Any,
        state: _StreamingResponseSpanState,
    ) -> None:
        self._manager = manager
        self._state = state
        self._response: Any = None
        self._finalizer = weakref.finalize(self, _finish_span, state, None, None)

    def _finish(
        self,
        output: Optional[Any],
        error_info: Optional[ErrorInfoDict],
    ) -> None:
        self._finalizer.detach()
        _finish_span(self._state, output=output, error_info=error_info)

    async def __aenter__(self) -> Any:
        try:
            self._response = await self._manager.__aenter__()
        except BaseException as exception:
            LOGGER.debug(
                "Exception raised entering async TTS streaming response: %s",
                str(exception),
                exc_info=True,
            )
            self._finish(
                output=None,
                error_info=error_info_collector.collect(exception),
            )
            raise
        return self._response

    async def __aexit__(
        self,
        exc_type: Optional[Type[BaseException]],
        exc_val: Optional[BaseException],
        exc_tb: Optional[TracebackType],
    ) -> Any:
        try:
            suppress = await self._manager.__aexit__(exc_type, exc_val, exc_tb)
        except BaseException as exit_exception:
            LOGGER.debug(
                "Exception raised exiting async TTS streaming response: %s",
                str(exit_exception),
                exc_info=True,
            )
            self._finish(
                output=None,
                error_info=error_info_collector.collect(exit_exception),
            )
            raise

        error_info = _collect_exit_error_info(exc_type, exc_val, suppress)
        self._finish(
            output=self._response if error_info is None else None,
            error_info=error_info,
        )
        return suppress

    def __getattr__(self, name: str) -> Any:
        return getattr(self._manager, name)


class TTSStreamingResponseCreateTrackDecorator(base_track_decorator.BaseTrackDecorator):
    """
    Decorator for tracking OpenAI TTS streaming response API calls.

    Handles: audio.speech.with_streaming_response.create

    The streaming response API returns a sync or async context manager. The
    actual HTTP request is only sent when entering the context manager, so
    `_streams_handler` wraps the returned manager in a proxy that keeps the
    span open until exit (or records errors if entry or the body raises).
    """

    def __init__(self, provider: str) -> None:
        super().__init__()
        self.provider = provider

    @override
    def _decorate(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
    ) -> Callable:
        # On AsyncOpenAI, with_streaming_response.create is a sync function that
        # wraps the async speech.create with functools.wraps and returns an async
        # context manager. The base class would see the coroutine function through
        # __wrapped__ and return a coroutine, which `async with` cannot enter.
        if getattr(func, "opik_tracked", False):
            return func

        return self._tracked_sync(func=func, track_options=track_options)

    @override
    def _start_span_inputs_preprocessor(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> arguments_helpers.StartSpanParameters:
        assert kwargs is not None, (
            "Expected kwargs to be not None in "
            "audio.speech.with_streaming_response.create(**kwargs)"
        )

        name = track_options.name if track_options.name is not None else func.__name__

        metadata = track_options.metadata if track_options.metadata is not None else {}

        input_data, new_metadata = dict_utils.split_dict_by_keys(
            kwargs, keys=TTS_CREATE_KWARGS_KEYS_TO_LOG_AS_INPUTS
        )
        new_metadata = _credential_arguments.remove_credentials(new_metadata)
        metadata = dict_utils.deepmerge(metadata, new_metadata)
        metadata.update(
            {
                "created_from": "openai",
                "type": "openai_tts",
                "streaming": True,
            }
        )

        tags = ["openai", "tts"]
        model = kwargs.get("model", "tts-1")

        result = arguments_helpers.StartSpanParameters(
            name=name,
            input=input_data,
            type=track_options.type,
            tags=tags,
            metadata=metadata,
            project_name=track_options.project_name,
            model=model,
            provider=self.provider,
        )

        return result

    @override
    def _end_span_inputs_preprocessor(
        self,
        output: Any,
        capture_output: bool,
        current_span_data: span.SpanData,
    ) -> arguments_helpers.EndSpanParameters:
        usage = None
        output_data: Optional[Dict[str, Any]] = None
        metadata: Dict[str, Any] = {"streaming": True}

        # Calculate character-based usage from the input text
        input_text = ""
        if current_span_data.input is not None:
            input_text = current_span_data.input.get("input", "")

        input_characters = len(input_text) if isinstance(input_text, str) else 0

        if input_characters > 0:
            usage = {
                "completion_tokens": 0,
                "prompt_tokens": input_characters,
                "total_tokens": input_characters,
                "input_characters": input_characters,
            }
            metadata["input_characters"] = input_characters

        # The output is the streaming response yielded by the context manager.
        # We extract what we can from HTTP headers without consuming the stream.
        if output is not None:
            try:
                # The streaming response object wraps an httpx.Response
                if hasattr(output, "headers"):
                    content_type = output.headers.get("content-type", "audio/mpeg")
                    content_length = output.headers.get("content-length")
                    output_data = {
                        "content_type": content_type,
                    }
                    if content_length is not None:
                        output_data["content_length"] = int(content_length)
                        metadata["audio_bytes"] = int(content_length)
                elif hasattr(output, "http_response") and hasattr(
                    output.http_response, "headers"
                ):
                    headers = output.http_response.headers
                    content_type = headers.get("content-type", "audio/mpeg")
                    output_data = {"content_type": content_type}
                else:
                    output_data = {"type": "streaming_audio_response"}
            except Exception:
                LOGGER.debug(
                    "Failed to extract TTS streaming response metadata",
                    exc_info=True,
                )
                output_data = {"type": "streaming_audio_response"}

        return arguments_helpers.EndSpanParameters(
            output=output_data,
            usage=usage,
            metadata=metadata,
            model=current_span_data.model,
            provider=self.provider,
        )

    @override
    def _streams_handler(
        self,
        output: Any,
        capture_output: bool,
        generations_aggregator: Optional[Callable[[List[Any]], Any]],
    ) -> Optional[Any]:
        if output is None:
            return None

        if hasattr(output, "__aenter__") and hasattr(output, "__aexit__"):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            state = _StreamingResponseSpanState(
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                capture_output=capture_output,
                finally_callback=self._after_call,
            )
            return _TrackedAsyncStreamingResponseManager(manager=output, state=state)

        if hasattr(output, "__enter__") and hasattr(output, "__exit__"):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            state = _StreamingResponseSpanState(
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                capture_output=capture_output,
                finally_callback=self._after_call,
            )
            return _TrackedSyncStreamingResponseManager(manager=output, state=state)

        NOT_A_STREAM = None
        return NOT_A_STREAM
