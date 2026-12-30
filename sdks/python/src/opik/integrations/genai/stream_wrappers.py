import functools
import logging
import weakref
from typing import (
    Any,
    AsyncIterator,
    Callable,
    Dict,
    Iterator,
    List,
    Optional,
)

from google.genai import types as genai_types

from opik import logging_messages
from opik.api_objects import span, trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)


def _try_aggregate_items(
    items: List[genai_types.GenerateContentResponse],
    generations_aggregator: Callable[
        [List[genai_types.GenerateContentResponse]], genai_types.GenerateContentResponse
    ],
) -> Optional[genai_types.GenerateContentResponse]:
    try:
        return generations_aggregator(items)
    except Exception:
        LOGGER.error(
            logging_messages.FAILED_TO_AGGREGATE_GENERATORS_YIELDED_VALUES_WITH_PROVIDED_AGGREGATOR_IN_TRACKED_FUNCTION,
            items,
            generations_aggregator,
            exc_info=True,
        )
        return None


def _new_state() -> Dict[str, Any]:
    return {"items": [], "finished": False}


def _finish(
    state: Dict[str, Any],
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    # One-shot: the finalizer and the body's `finally` can both get here for
    # the same stream, and only the first one may end the span.
    if state["finished"]:
        return
    state["finished"] = True
    finally_callback(
        output=output,
        error_info=error_info,
        generators_span_to_end=span_to_end,
        generators_trace_to_end=trace_to_end,
        capture_output=True,
    )


def _end_abandoned_stream(
    state: Dict[str, Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[
        [List[genai_types.GenerateContentResponse]], genai_types.GenerateContentResponse
    ],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> None:
    """End the span of a stream that is collected before it finishes.

    A generator's body, and so its ``finally``, does not run until the first
    ``next()``. The span is already popped from the decorator by the time the
    wrapper is built, so a stream that is created and then dropped would leave
    it open for good. Registered with ``weakref.finalize``, the same way the
    Cohere/Ollama and LiteLLM integrations do it.

    Stopping early is not an error, so whatever was read is aggregated and
    reported without one. A stream that was never read has no output.
    """
    items = state["items"]
    _finish(
        state,
        output=(_try_aggregate_items(items, generations_aggregator) if items else None),
        error_info=None,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        finally_callback=finally_callback,
    )


def wrap_sync_iterator(
    stream: Iterator[genai_types.GenerateContentResponse],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[
        [List[genai_types.GenerateContentResponse]], genai_types.GenerateContentResponse
    ],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Iterator[genai_types.GenerateContentResponse]:
    finalizer: Optional[weakref.finalize] = None
    state = _new_state()

    def wrapper() -> Iterator[genai_types.GenerateContentResponse]:
        items = state["items"]

        try:
            error_info: Optional[ErrorInfoDict] = None
            for item in stream:
                items.append(item)

                yield item
        except Exception as exception:
            LOGGER.debug(
                "Exception raised in genai response stream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        finally:
            if finalizer is not None:
                finalizer.detach()
            output = (
                None
                if error_info is not None
                else _try_aggregate_items(items, generations_aggregator)
            )

            _finish(
                state,
                output=output,
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
            )

    generator = wrapper()
    finalizer = weakref.finalize(
        generator,
        _end_abandoned_stream,
        state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )
    return generator


def wrap_async_iterator(
    stream: AsyncIterator[genai_types.GenerateContentResponse],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[
        [List[genai_types.GenerateContentResponse]], genai_types.GenerateContentResponse
    ],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> AsyncIterator[genai_types.GenerateContentResponse]:
    finalizer: Optional[weakref.finalize] = None
    state = _new_state()

    async def wrapper() -> AsyncIterator[genai_types.GenerateContentResponse]:
        items = state["items"]

        try:
            error_info: Optional[ErrorInfoDict] = None
            async for item in stream:
                items.append(item)

                yield item
        except Exception as exception:
            LOGGER.debug(
                "Exception raised in genai response stream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        finally:
            if finalizer is not None:
                finalizer.detach()
            output = (
                None
                if error_info is not None
                else _try_aggregate_items(items, generations_aggregator)
            )

            _finish(
                state,
                output=output,
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
            )

    generator = wrapper()
    finalizer = weakref.finalize(
        generator,
        _end_abandoned_stream,
        state,
        span_to_end,
        trace_to_end,
        generations_aggregator,
        finally_callback,
    )
    return generator


def generator_function_to_normal_function(
    generator_function: Callable[..., Iterator[genai_types.GenerateContentResponse]],
) -> Callable[..., Iterator[genai_types.GenerateContentResponse]]:
    @functools.wraps(generator_function)
    def generator_wrapper(
        *args: Any,
        **kwargs: Any,
    ) -> Iterator[genai_types.GenerateContentResponse]:
        return generator_function(*args, **kwargs)

    return generator_wrapper
