import functools
import json
import logging
import weakref
from typing import Any, Callable, Dict, Iterator, List, Optional

import botocore.eventstream
import botocore.response

import opik.api_objects.span as span
import opik.api_objects.trace as trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.integrations import _stream_wrappers
from opik.types import ErrorInfoDict

from .. import types

LOGGER = logging.getLogger(__name__)


__original_streaming_body_read = botocore.response.StreamingBody.read


def _end_unread_streaming_body(
    state: Dict[str, bool],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    if state["finished"]:
        return
    state["finished"] = True
    finally_callback(
        output=None,
        error_info=None,
        generators_span_to_end=span_to_end,
        generators_trace_to_end=trace_to_end,
        capture_output=True,
    )


def wrap_invoke_model_response(
    output: types.InvokeModelOutput,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> types.InvokeModelOutput:
    streaming_body = output["body"]

    @functools.wraps(__original_streaming_body_read)
    def wrapped_read(self: botocore.response.StreamingBody, *args, **kwargs):  # type: ignore
        error_info: Optional[ErrorInfoDict] = None
        result = None
        try:
            result = __original_streaming_body_read(self, *args, **kwargs)
            return result
        except Exception as exception:
            LOGGER.debug(
                "Exception raised from botocore.response.StreamingBody: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        finally:
            if hasattr(self, "opik_tracked_instance"):
                delattr(self, "opik_tracked_instance")
                finalizer = getattr(self, "opik_finalizer", None)
                if finalizer is not None:
                    finalizer.detach()
                state = getattr(self, "opik_state", None)
                already_finished = state is not None and state["finished"]
                if not already_finished:
                    if state is not None:
                        state["finished"] = True
                    response_metadata = self.opik_response_metadata

                    if error_info is None and result is not None:
                        try:
                            parsed_body = json.loads(result)
                            body_output = {
                                "body": parsed_body,
                                "ResponseMetadata": response_metadata,
                            }
                            LOGGER.debug(
                                "Successfully parsed response body with keys: %s",
                                list(parsed_body.keys()),
                            )
                        except (json.JSONDecodeError, TypeError) as e:
                            LOGGER.debug("Failed to parse response body as JSON: %s", e)
                            body_output = {
                                "body": {},
                                "ResponseMetadata": response_metadata,
                            }
                    else:
                        LOGGER.debug(
                            "Error occurred or result is None, using empty body"
                        )
                        body_output = {
                            "body": {},
                            "ResponseMetadata": response_metadata,
                        }

                    self.opik_finally_callback(
                        output=body_output,
                        error_info=error_info,
                        generators_span_to_end=self.opik_span_to_end,
                        generators_trace_to_end=self.opik_trace_to_end,
                        capture_output=True,
                    )

    state = {"finished": False}
    finalizer = weakref.finalize(
        streaming_body,
        _end_unread_streaming_body,
        state,
        span_to_end,
        trace_to_end,
        finally_callback,
    )

    botocore.response.StreamingBody.read = wrapped_read
    streaming_body.opik_tracked_instance = True
    # Kept on the instance, not in the class-level wrapper: the wrapper is replaced on
    # every call, so a body read after a later invoke_model call would otherwise end
    # that later call's span with this body.
    streaming_body.opik_response_metadata = output["ResponseMetadata"]
    streaming_body.opik_span_to_end = span_to_end
    streaming_body.opik_trace_to_end = trace_to_end
    streaming_body.opik_finally_callback = finally_callback
    streaming_body.opik_state = state
    streaming_body.opik_finalizer = finalizer

    return output


def wrap_invoke_model_with_response_stream_response(
    stream: botocore.eventstream.EventStream,
    capture_output: bool,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Any],
    response_metadata: Dict[str, Any],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Iterator[Any]:
    def _aggregate_with_metadata(items: List[Any]) -> Any:
        output = generations_aggregator(items)
        output.response_metadata = response_metadata
        return output

    return _stream_wrappers.wrap_sync_stream(
        stream=stream,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        generations_aggregator=_aggregate_with_metadata,
        finally_callback=finally_callback,
        capture_output=capture_output,
    )
