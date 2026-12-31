import logging
import json
from typing import Optional, Callable, List, Any, Dict, Generator

import botocore.response
import functools

import opik.api_objects.span as span
import opik.api_objects.trace as trace
from opik.types import ErrorInfoDict
from opik.decorator import generator_wrappers, error_info_collector
from .. import types

import botocore.eventstream

LOGGER = logging.getLogger(__name__)


__original_streaming_body_read = botocore.response.StreamingBody.read
__original_streaming_body_readlines = botocore.response.StreamingBody.readlines
__original_streaming_body_close = botocore.response.StreamingBody.close


def _read_amt(args: tuple, kwargs: dict) -> Optional[int]:
    if args:
        return args[0]
    return kwargs.get("amt")


def _streaming_body_fully_read(
    streaming_body: botocore.response.StreamingBody,
    amt: Optional[int],
    result: Optional[bytes],
) -> bool:
    # read() with no size consumes the rest of the body. A sized read can return
    # a short chunk without being at EOF, so only treat it as complete when the
    # stream reports that every byte has been consumed.
    if amt is None:
        return True
    if result == b"":
        return True
    content_length = getattr(streaming_body, "_content_length", None)
    amount_read = getattr(streaming_body, "_amount_read", None)
    return (
        content_length is not None
        and amount_read is not None
        and amount_read >= content_length
    )


def _finish_tracked_streaming_body(
    streaming_body: botocore.response.StreamingBody,
    body_bytes: Optional[bytes],
    error_info: Optional[ErrorInfoDict],
) -> None:
    if not hasattr(streaming_body, "opik_tracked_instance"):
        return

    delattr(streaming_body, "opik_tracked_instance")
    response_metadata = getattr(streaming_body, "opik_response_metadata")

    if error_info is None and body_bytes is not None:
        try:
            parsed_body = json.loads(body_bytes)
            output = {
                "body": parsed_body,
                "ResponseMetadata": response_metadata,
            }
            LOGGER.debug(
                "Successfully parsed response body with keys: %s",
                list(parsed_body.keys()),
            )
        except (json.JSONDecodeError, TypeError) as e:
            LOGGER.debug("Failed to parse response body as JSON: %s", e)
            output = {"body": {}, "ResponseMetadata": response_metadata}
    else:
        LOGGER.debug("Error occurred or result is None, using empty body")
        output = {"body": {}, "ResponseMetadata": response_metadata}

    getattr(streaming_body, "opik_finally_callback")(
        output=output,
        error_info=error_info,
        generators_span_to_end=getattr(streaming_body, "opik_span_to_end"),
        generators_trace_to_end=getattr(streaming_body, "opik_trace_to_end"),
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
                if error_info is not None:
                    _finish_tracked_streaming_body(self, None, error_info)
                else:
                    chunks = getattr(self, "opik_body_chunks", None)
                    if chunks is None:
                        chunks = []
                        setattr(self, "opik_body_chunks", chunks)
                    if result:
                        chunks.append(result)
                    if _streaming_body_fully_read(
                        self, _read_amt(args, kwargs), result
                    ):
                        _finish_tracked_streaming_body(self, b"".join(chunks), None)

    @functools.wraps(__original_streaming_body_readlines)
    def wrapped_readlines(self: botocore.response.StreamingBody, *args, **kwargs):  # type: ignore
        error_info: Optional[ErrorInfoDict] = None
        lines = None
        try:
            lines = __original_streaming_body_readlines(self, *args, **kwargs)
            return lines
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
                chunks = list(getattr(self, "opik_body_chunks", []))
                if error_info is None and lines is not None:
                    chunks.extend(lines)
                    _finish_tracked_streaming_body(self, b"".join(chunks), None)
                else:
                    _finish_tracked_streaming_body(self, None, error_info)

    @functools.wraps(__original_streaming_body_close)
    def wrapped_close(self: botocore.response.StreamingBody, *args, **kwargs):  # type: ignore
        try:
            return __original_streaming_body_close(self, *args, **kwargs)
        finally:
            if hasattr(self, "opik_tracked_instance"):
                chunks = getattr(self, "opik_body_chunks", None)
                body_bytes = b"".join(chunks) if chunks else None
                _finish_tracked_streaming_body(self, body_bytes, None)

    setattr(botocore.response.StreamingBody, "read", wrapped_read)
    setattr(botocore.response.StreamingBody, "readlines", wrapped_readlines)
    setattr(botocore.response.StreamingBody, "close", wrapped_close)
    setattr(streaming_body, "opik_tracked_instance", True)
    # Kept on the instance, not in the class-level wrapper: the wrapper is replaced on
    # every call, so a body read after a later invoke_model call would otherwise end
    # that later call's span with this body.
    setattr(streaming_body, "opik_response_metadata", output["ResponseMetadata"])
    setattr(streaming_body, "opik_span_to_end", span_to_end)
    setattr(streaming_body, "opik_trace_to_end", trace_to_end)
    setattr(streaming_body, "opik_finally_callback", finally_callback)

    return output


def wrap_invoke_model_with_response_stream_response(
    stream: botocore.eventstream.EventStream,
    capture_output: bool,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Any],
    response_metadata: Dict[str, Any],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Generator[Any, None, None]:
    items: List[Dict[str, Any]] = []
    error_info: Optional[ErrorInfoDict] = None

    try:
        for item in stream:
            items.append(item)

            yield item
    except Exception as exception:
        LOGGER.debug(
            "Exception raised from botocore.eventstream.EventStream: %s",
            str(exception),
            exc_info=True,
        )
        error_info = error_info_collector.collect(exception)
        raise exception
    finally:
        if error_info is None:
            output = generations_aggregator(items)
            output.response_metadata = response_metadata
        else:
            output = None

        finally_callback(
            output=output,
            error_info=error_info,
            generators_span_to_end=span_to_end,
            generators_trace_to_end=trace_to_end,
            capture_output=capture_output,
        )
