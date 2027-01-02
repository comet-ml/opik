import logging
import warnings
from typing import Any, Callable, Dict, List, Optional, Tuple, Union

import anthropic
from anthropic.types import Message as AnthropicMessage
from typing_extensions import override

import opik.dict_utils as dict_utils
import opik.llm_usage as llm_usage
from opik.api_objects import span
from opik.decorator import arguments_helpers, base_track_decorator
from opik.integrations import _credential_arguments

from . import raw_response, stream_patchers

LOGGER = logging.getLogger(__name__)

KWARGS_KEYS_TO_LOG_AS_INPUTS = ["messages", "system", "tools", "output_format"]
RESPONSE_KEYS_TO_LOG_AS_OUTPUT = ["content"]


class AnthropicMessagesCreateDecorator(base_track_decorator.BaseTrackDecorator):
    """
    An implementation of BaseTrackDecorator designed specifically for tracking
    calls of `[Anthropic.AsyncAnthropic].messages.create` method.
    """

    def __init__(self, provider: str) -> None:
        self.provider: str = provider

    @override
    def _start_span_inputs_preprocessor(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> arguments_helpers.StartSpanParameters:
        assert kwargs is not None, (
            "Expected kwargs to be not None in Anthropic.messages.create(**kwargs)"
        )
        # Copy: track_options.metadata is shared by every call of this client.
        metadata = dict(track_options.metadata or {})
        name = track_options.name if track_options.name is not None else func.__name__

        input, metadata_from_kwargs = dict_utils.split_dict_by_keys(
            kwargs, KWARGS_KEYS_TO_LOG_AS_INPUTS
        )
        metadata.update(_credential_arguments.remove_credentials(metadata_from_kwargs))
        metadata["created_from"] = "anthropic"
        tags = ["anthropic"]

        result = arguments_helpers.StartSpanParameters(
            name=name,
            input=input,
            type=track_options.type,
            tags=tags,
            metadata=metadata,
            project_name=track_options.project_name,
            model=kwargs.get("model", None),
            provider=self.provider,
        )

        return result

    @override
    def _end_span_inputs_preprocessor(
        self,
        output: Union[str, AnthropicMessage],
        capture_output: bool,
        current_span_data: span.SpanData,
    ) -> arguments_helpers.EndSpanParameters:
        output = raw_response.parse_for_logging(output)

        if isinstance(output, str):
            output = {"error": output}
            result = arguments_helpers.EndSpanParameters(output=output)

            return result

        usage_dict = output.usage.model_dump()
        opik_usage = llm_usage.try_build_opik_usage_or_log_error(
            provider=self.provider,
            usage=usage_dict,
            logger=LOGGER,
            error_message="Failed to log token usage from anthropic call",
        )
        # Anthropic's messages.parse() returns ParsedMessage with ParsedTextBlock
        # in content, but ParsedTextBlock isn't in Message.content's discriminated
        # union — Pydantic warns for every union variant it can't match during
        # serialization. The data serializes correctly; the warnings are noise.
        with warnings.catch_warnings():
            warnings.filterwarnings(
                "ignore",
                message="Pydantic serializer warnings",
            )
            output_dict = output.model_dump()
        span_output, metadata = dict_utils.split_dict_by_keys(
            output_dict, RESPONSE_KEYS_TO_LOG_AS_OUTPUT
        )
        model = metadata.get("model")

        if usage_dict.get("iterations"):
            metadata["usage.iterations"] = usage_dict["iterations"]

        result = arguments_helpers.EndSpanParameters(
            output=span_output, usage=opik_usage, metadata=metadata, model=model
        )

        return result

    @override
    def _streams_handler(
        self,
        output: Any,
        capture_output: bool,
        generations_aggregator: Optional[Callable[[List[Any]], Any]],
    ) -> Union[
        None, anthropic.MessageStreamManager, anthropic.AsyncMessageStreamManager
    ]:
        if isinstance(output, anthropic.MessageStreamManager):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            return stream_patchers.patch_sync_message_stream_manager(
                output,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=self._after_call,
            )

        if isinstance(output, anthropic.AsyncMessageStreamManager):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            return stream_patchers.patch_async_message_stream_manager(
                output,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=self._after_call,
            )

        # The stream is patched in place, so returning `output` gives the caller the
        # patched stream, or the raw response that holds it.
        stream = raw_response.try_parse(output)

        if isinstance(stream, anthropic.Stream):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            stream_patchers.patch_sync_stream(
                stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=self._after_call,
            )
            return output

        if isinstance(stream, anthropic.AsyncStream):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            stream_patchers.patch_async_stream(
                stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=self._after_call,
            )
            return output

        try:
            from anthropic.lib.streaming._beta_messages import (
                BetaAsyncMessageStreamManager,
                BetaMessageStreamManager,
            )

            if isinstance(output, BetaMessageStreamManager):
                span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
                return stream_patchers.patch_sync_beta_message_stream_manager(
                    output,
                    span_to_end=span_to_end,
                    trace_to_end=trace_to_end,
                    finally_callback=self._after_call,
                )

            if isinstance(output, BetaAsyncMessageStreamManager):
                span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
                return stream_patchers.patch_async_beta_message_stream_manager(
                    output,
                    span_to_end=span_to_end,
                    trace_to_end=trace_to_end,
                    finally_callback=self._after_call,
                )
        except ImportError:
            pass

        NOT_A_STREAM = None

        return NOT_A_STREAM
