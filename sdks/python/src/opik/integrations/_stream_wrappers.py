"""Span-ending wrappers for integrations whose streaming call returns a plain
generator rather than a stream object (Cohere's ``chat_stream()``, Ollama's
``chat(stream=True)``).

Nothing is patched on a class, which keeps the per-call aggregator and callback
where they belong, on the closure, and leaves untracked streams untouched.
"""

import logging
import weakref
from typing import (
    Any,
    AsyncIterator,
    Callable,
    Dict,
    Iterable,
    Iterator,
    List,
    Optional,
)

from opik.api_objects import span, trace
from opik.decorator import error_info_collector, generator_wrappers
from opik.types import ErrorInfoDict

LOGGER = logging.getLogger(__name__)


def _new_state() -> Dict[str, Any]:
    return {"items": [], "finished": False}


def _finish(
    state: Dict[str, Any],
    output: Optional[Any],
    error_info: Optional[ErrorInfoDict],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
    capture_output: bool = True,
) -> None:
    # One-shot: the finalizer and the body's `finally` can both get here for
    # the same stream, and only the first one may end the span.
    if state["finished"]:
        return
    state["finished"] = True
    finally_callback(
        output=output,
        error_info=error_info,
        capture_output=capture_output,
        generators_span_to_end=span_to_end,
        generators_trace_to_end=trace_to_end,
    )


def _end_abandoned_stream(
    state: Dict[str, Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
    capture_output: bool = True,
) -> None:
    """End the span of a stream that is collected before it finishes.

    A generator's body, and so its ``finally``, does not run until the first
    ``next()``. The span is already popped from the decorator by the time the
    wrapper is built, so a stream that is created and then dropped would leave
    it open for good. Registered with ``weakref.finalize``, the same way the
    LiteLLM integration does it.

    CPython clears a generator's weakrefs *before* running its close, for sync
    and async alike, so this fires first whenever a suspended stream is
    collected, and it is the only thing that runs for an async generator whose
    event loop was closed without ``shutdown_asyncgens()``.

    Stopping early is not an error, so whatever was read is aggregated and
    reported without one, as ``@track`` generators and the LiteLLM integration
    do. A stream that was never read has no output.
    """
    items = state["items"]
    _finish(
        state,
        output=generations_aggregator(items) if items else None,
        error_info=None,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        finally_callback=finally_callback,
        capture_output=capture_output,
    )


def wrap_sync_stream(
    stream: Iterable[Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
    capture_output: bool = True,
) -> Iterator[Any]:
    """Wrap a provider's streaming generator so its span ends exactly once."""

    finalizer: Optional[weakref.finalize] = None
    state = _new_state()

    def wrapper() -> Iterator[Any]:
        error_info: Optional[ErrorInfoDict] = None
        try:
            for item in stream:
                state["items"].append(item)
                yield item
        except GeneratorExit:
            # The caller stopped reading (`break`, `close()`). Not an error:
            # `finally` reports what was read.
            raise
        except Exception as exception:
            LOGGER.debug(
                "Exception raised from stream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        except BaseException as exception:
            # KeyboardInterrupt and the like are not Exception subclasses, and
            # they do end the call, so they are recorded as errors.
            LOGGER.debug(
                "Stream interrupted: %s",
                type(exception).__name__,
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise
        finally:
            if finalizer is not None:
                finalizer.detach()
            _finish(
                state,
                output=(
                    generations_aggregator(state["items"])
                    if error_info is None
                    else None
                ),
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
                capture_output=capture_output,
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
        capture_output,
    )
    return generator


def wrap_async_stream(
    stream: AsyncIterator[Any],
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Optional[Any]],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
    capture_output: bool = True,
) -> AsyncIterator[Any]:
    """Async counterpart of :func:`wrap_sync_stream`."""

    finalizer: Optional[weakref.finalize] = None
    state = _new_state()

    async def wrapper() -> AsyncIterator[Any]:
        error_info: Optional[ErrorInfoDict] = None
        try:
            async for item in stream:
                state["items"].append(item)
                yield item
        except GeneratorExit:
            # The caller stopped reading (`break`, `aclose()`). Not an error:
            # `finally` reports what was read.
            raise
        except Exception as exception:
            LOGGER.debug(
                "Exception raised from async stream: %s",
                str(exception),
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise exception
        except BaseException as exception:
            # asyncio.CancelledError and KeyboardInterrupt are not Exception
            # subclasses, and they do end the call, so they are recorded as
            # errors.
            LOGGER.debug(
                "Async stream interrupted: %s",
                type(exception).__name__,
                exc_info=True,
            )
            error_info = error_info_collector.collect(exception)
            raise
        finally:
            if finalizer is not None:
                finalizer.detach()
            _finish(
                state,
                output=(
                    generations_aggregator(state["items"])
                    if error_info is None
                    else None
                ),
                error_info=error_info,
                span_to_end=span_to_end,
                trace_to_end=trace_to_end,
                finally_callback=finally_callback,
                capture_output=capture_output,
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
        capture_output,
    )
    return generator
