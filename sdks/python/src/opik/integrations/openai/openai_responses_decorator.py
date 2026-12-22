import logging
from typing import (
    Any,
    Callable,
    Dict,
    List,
    Optional,
    Tuple,
)
from typing_extensions import override

import openai
from openai import _legacy_response, _types as _openai_types

from opik.types import LLMProvider
import opik.dict_utils as dict_utils
import opik.llm_usage as llm_usage
from opik.api_objects import span
from opik.decorator import arguments_helpers, base_track_decorator
from opik.integrations import _credential_arguments
from openai.types import responses as openai_responses

from . import stream_patchers, web_search_usage

LOGGER = logging.getLogger(__name__)

KWARGS_KEYS_TO_LOG_AS_INPUTS = [
    "input",
    "instructions",
    "reasoning",
    "previous_response_id",
]
RESPONSE_KEYS_TO_LOG_AS_OUTPUT = [
    "output",
    "choices",
    "reasoning",
]


class OpenaiResponsesTrackDecorator(base_track_decorator.BaseTrackDecorator):
    """
    An implementation of BaseTrackDecorator designed specifically for tracking
    calls of OpenAI's `responses.create` and `responses.parse` functions.
    """

    def __init__(self) -> None:
        super().__init__()
        self.provider = "openai"

    @override
    def _start_span_inputs_preprocessor(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> arguments_helpers.StartSpanParameters:
        assert kwargs is not None, (
            "Expected kwargs to be not None in responses.create(**kwargs) or responses.parse(**kwargs)"
        )

        name = track_options.name if track_options.name is not None else func.__name__

        metadata = track_options.metadata if track_options.metadata is not None else {}

        kwargs = _remove_not_given_sentinel_values(kwargs)
        input, new_metadata = dict_utils.split_dict_by_keys(
            kwargs, keys=KWARGS_KEYS_TO_LOG_AS_INPUTS
        )
        new_metadata = _credential_arguments.remove_credentials(new_metadata)
        metadata = dict_utils.deepmerge(metadata, new_metadata)
        metadata.update(
            {
                "created_from": "openai",
                "type": "openai_responses",
            }
        )

        tags = ["openai"]
        model = kwargs.get("model", None)
        result = arguments_helpers.StartSpanParameters(
            name=name,
            input=input,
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
        output = _parse_raw_response(output)

        assert isinstance(output, openai_responses.Response)

        result_dict = output.model_dump(mode="json")

        output_data, metadata = dict_utils.split_dict_by_keys(
            result_dict, RESPONSE_KEYS_TO_LOG_AS_OUTPUT
        )
        # The response repeats the request's tools, MCP server options included.
        metadata = _credential_arguments.remove_credentials(metadata)

        opik_usage = None
        if result_dict.get("usage") is not None:
            # Usage is always parsed with the OpenAI converter: here "openai"
            # denotes the usage payload format, not the span's provider (which
            # may be overridden when the client targets an OpenAI-compatible API).
            opik_usage = llm_usage.try_build_opik_usage_or_log_error(
                provider=LLMProvider.OPENAI,
                usage=web_search_usage.with_web_search_requests(
                    result_dict["usage"], result_dict
                ),
                logger=LOGGER,
                error_message="Failed to log token usage from openai responses call",
            )

        model = result_dict.get("model", None)

        result = arguments_helpers.EndSpanParameters(
            output=output_data,
            usage=opik_usage,
            metadata=metadata,
            model=model,
            provider=self.provider,
        )

        return result

    @override
    def _streams_handler(  # type: ignore
        self,
        output: Any,
        capture_output: bool,
        generations_aggregator: Optional[Callable[[List[Any]], Any]],
    ) -> Optional[Any]:
        assert generations_aggregator is not None, (
            "OpenAI decorator will always get aggregator function as input"
        )

        # The stream is patched in place, so returning `output` gives the caller the
        # patched stream, or the raw response that holds it.
        stream = _get_stream(output)

        if isinstance(stream, openai.Stream):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            stream_patchers.patch_sync_stream(
                stream=stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                generations_aggregator=generations_aggregator,
                finally_callback=self._after_call,
            )
            return output

        if isinstance(stream, openai.AsyncStream):
            span_to_end, trace_to_end = base_track_decorator.pop_end_candidates()
            stream_patchers.patch_async_stream(
                stream=stream,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                generations_aggregator=generations_aggregator,
                finally_callback=self._after_call,
            )
            return output

        NOT_A_STREAM = None
        return NOT_A_STREAM


def _parse_raw_response(output: Any) -> Any:
    """
    Callers like langchain-openai call the Responses API through
    `with_raw_response` to read response headers, which returns the unparsed HTTP
    response instead of a Response. `parse()` caches its result, so the caller
    still gets the same object from its own `parse()` call.
    """
    if isinstance(output, _legacy_response.LegacyAPIResponse):
        return output.parse()

    return output


def _get_stream(output: Any) -> Any:
    """
    With `stream=True`, `with_raw_response` returns a raw response that holds the
    stream. `parse()` returns that stream without reading from it.
    """
    try:
        return _parse_raw_response(output)
    except Exception:
        # Not a stream: a response that can't be parsed, for example because its text
        # doesn't match `text_format`. The caller must get this error from its own
        # `parse()` call, not from the API call.
        return output


def _remove_not_given_sentinel_values(dict_: Dict[str, Any]) -> Dict[str, Any]:
    """
    Under the hood of `responses.stream()` openai calls `responses.create(..)` and
    passes every argument the caller left out as a NOT_GIVEN/omit sentinel.
    """
    return {
        key: value
        for key, value in dict_.items()
        if not isinstance(value, (_openai_types.NotGiven, _openai_types.Omit))
    }
