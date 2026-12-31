import asyncio
import atexit
import contextlib
import logging
import threading
import weakref
from typing import (
    Any,
    AsyncGenerator,
    Awaitable,
    Callable,
    Generator,
    List,
    Optional,
    Protocol,
    TypeVar,
    Generic,
)

import opik.context_storage as context_storage
import opik.tracing_runtime_config as tracing_runtime_config
import opik.logging_messages as logging_messages
from opik.api_objects import span, trace
from opik.types import DistributedTraceHeadersDict, ErrorInfoDict

from . import (
    arguments_helpers,
    error_info_collector,
    opik_args,
    span_creation_handler,
)

LOGGER = logging.getLogger(__name__)

# Wrappers whose span was started but not ended yet. `__del__` does not run for
# objects still alive at interpreter exit, so these are ended from an atexit hook
# that runs before Opik's own exit-time flush.
_UNFINISHED_GENERATORS: "weakref.WeakSet[BaseTrackedGenerator]" = weakref.WeakSet()
_exit_hook_lock = threading.Lock()
_exit_hook_registered = False


YieldType = TypeVar("YieldType")


class FinishGeneratorCallback(Protocol):
    def __call__(
        self,
        output: Any,
        error_info: Optional[ErrorInfoDict],
        capture_output: bool,
        generators_span_to_end: Optional[span.SpanData] = None,
        generators_trace_to_end: Optional[trace.TraceData] = None,
        flush: bool = False,
        *,
        end_handed_over_trace_only: bool = False,
    ) -> None: ...


class BaseTrackedGenerator(Generic[YieldType]):
    def __init__(
        self,
        start_span_arguments: arguments_helpers.StartSpanParameters,
        opik_distributed_trace_headers: Optional[DistributedTraceHeadersDict],
        track_options: arguments_helpers.TrackOptions,
        finally_callback: FinishGeneratorCallback,
        opik_args_data: Optional[opik_args.OpikArgs] = None,
    ):
        self._start_span_arguments = start_span_arguments
        self._opik_distributed_trace_headers = opik_distributed_trace_headers
        self._track_options = track_options
        self._opik_args_data = opik_args_data

        self._created_span_data: Optional[span.SpanData] = None
        self._created_trace_data: Optional[trace.TraceData] = None

        self._accumulated_values: List[YieldType] = []

        self._finally_callback = finally_callback
        self._flush_when_ended = track_options.flush

        # A generator can stop being consumed at any point, and the span must be
        # ended exactly once however that happens: exhaustion, an error, an
        # explicit close, or the consumer simply dropping it.
        self._span_finished = False

        # A generator returned by a tracked call already owns the span/trace started
        # for that call, even before its first iteration. A directly tracked
        # generator function only creates them on the first iteration.
        self._tracking_attached = False
        self._iteration_started = False
        # Top-level call with create_duplicate_root_span=False: only a trace is owned,
        # there is no root span to end or to put on the context.
        self._trace_only = False

    def _has_tracking_data(self) -> bool:
        return self._created_span_data is not None or self._trace_only

    @contextlib.contextmanager
    def _tracking_context(self) -> Generator[None, None, None]:
        """Make this generator's span (or only its trace) current while it runs."""
        if self._created_span_data is not None:
            with context_storage.temporary_context(
                self._created_span_data, self._created_trace_data
            ):
                yield
            return

        with context_storage.temporary_trace_only_context(self._created_trace_data):
            yield

    def _call_finally(self, output: Any, error_info: Optional[ErrorInfoDict]) -> None:
        if self._trace_only:
            if not self._track_options.capture_output:
                # Unlike a span, a trace ended on its own does not go through
                # `_end_span_inputs_preprocessor`, which is what drops the output
                # when `capture_output=False`. Output set via `opik_context` is
                # kept, as ending without an output does not overwrite it.
                output = None
            self._finally_callback(
                output=output,
                error_info=error_info,
                capture_output=self._track_options.capture_output,
                flush=self._flush_when_ended,
                generators_span_to_end=None,
                generators_trace_to_end=self._created_trace_data,
                end_handed_over_trace_only=True,
            )
            return
        self._finally_callback(
            output=output,
            error_info=error_info,
            capture_output=self._track_options.capture_output,
            flush=self._flush_when_ended,
            generators_span_to_end=self._created_span_data,
            generators_trace_to_end=self._created_trace_data,
        )

    def attach_started_span(
        self,
        span_data: span.SpanData,
        trace_data: Optional[trace.TraceData],
    ) -> None:
        """Adopt a span already started for the call that returned this generator.

        Used when a tracked sync/async function returns a generator (for example a
        generator function behind `functools.wraps`). The call's span must end when
        the generator finishes, not when the wrapper returns the generator object.
        """
        if self._has_tracking_data():
            raise RuntimeError("tracked generator already has a span")
        self._created_span_data = span_data
        self._created_trace_data = trace_data
        self._tracking_attached = True
        _register_exit_hook()
        _UNFINISHED_GENERATORS.add(self)

    def attach_started_trace(self, trace_data: Optional[trace.TraceData]) -> None:
        """Adopt only the trace started for the call that returned this generator.

        Used when that top-level call was tracked with
        create_duplicate_root_span=False, so no root span exists. The trace ends
        when the generator finishes, and no span is logged for the generator.
        """
        if self._has_tracking_data():
            raise RuntimeError("tracked generator already has a span")
        self._created_trace_data = trace_data
        self._trace_only = True
        self._tracking_attached = True
        _register_exit_hook()
        _UNFINISHED_GENERATORS.add(self)

    def _ensure_span_and_trace_created(self) -> None:
        if self._has_tracking_data():
            return

        trace_args = self._opik_args_data.trace_args if self._opik_args_data else None
        result = span_creation_handler.create_span_respecting_context(
            self._start_span_arguments,
            self._opik_distributed_trace_headers,
            should_create_duplicate_root_span=self._track_options.create_duplicate_root_span,
            preset_trace_id=trace_args.id if trace_args else None,
            source=self._track_options.source,
        )
        # Same as a tracked function: opik_args only shape a trace created here.
        opik_args.apply_opik_args_to_trace(
            opik_args=self._opik_args_data, trace_data=result.trace_data
        )

        self._created_trace_data = result.trace_data
        if result.should_process_span_data:
            self._created_span_data = result.span_data
        else:
            # Top-level generator with create_duplicate_root_span=False: own only the
            # trace. `_trace_only` is the "creation happened" signal, so later chunks
            # do not start a new trace, and the body runs in the trace-only context.
            self._trace_only = True
            # Imported lazily: base_track_decorator imports this module.
            from . import base_track_decorator

            base_track_decorator._show_root_span_not_created_warning_if_needed(
                start_span_parameters=self._start_span_arguments,
                tracing_active=tracing_runtime_config.is_tracing_active(),
                should_process_span_data=False,
            )

        _register_exit_hook()
        _UNFINISHED_GENERATORS.add(self)

    def _mark_span_finished(self) -> bool:
        """Return True only for the first caller, which is the one that ends the span."""
        if self._span_finished:
            return False
        self._span_finished = True
        _UNFINISHED_GENERATORS.discard(self)
        return True

    def _finalize_if_unfinished(self) -> None:
        """End the span of a generator that stopped being consumed before it finished.

        Does nothing if the span has already been ended. A directly tracked generator
        function that was never iterated has no span yet, so nothing is ended. A
        generator returned by a tracked call owns its span/trace from the call, so if
        it is dropped without ever being iterated, that span/trace is ended without an
        output. Otherwise the span is ended with what the generator yielded.
        """
        if not self._has_tracking_data():
            return
        if self._tracking_attached and not self._iteration_started:
            self._end_unstarted_tracking()
            return
        self._end_span_with_yielded_output()

    def _end_unstarted_tracking(self) -> None:
        """End the span/trace of a returned generator that was never iterated.

        Its start may already be logged, so it is ended without an output.
        """
        if not self._mark_span_finished():
            return
        # The span and trace were taken off the context when they were attached,
        # and the callback ends the handed-over span/trace directly, so no context
        # is touched here.
        self._call_finally(output=None, error_info=None)

    def _finalize_at_exit(self) -> None:
        self._finalize_if_unfinished()

    def _disable_flush_in_finalizer(self) -> None:
        # The garbage collector can run `__del__` on a thread that holds one of the
        # SDK's locks or is sending a message, and a flush there would wait for that
        # same thread forever. A flush in a close scheduled on an event loop would
        # block that loop. The background thread sends the span instead.
        self._flush_when_ended = False

    def _handle_stop_iteration_before_raising(self) -> None:
        self._end_span_with_yielded_output()

    def _end_span_with_yielded_output(self) -> None:
        if not self._mark_span_finished():
            return

        output = _try_aggregate_items(
            self._accumulated_values,
            generations_aggregator=self._track_options.generations_aggregator,
        )
        # `flush=True` promises the same thing here as it does for a plain tracked
        # function: the data just logged is sent before control returns to the
        # caller. Only the end of the generator can honour it -- that is when the
        # span is logged -- so the flag is carried by the wrapper.
        self._call_finally(output=output, error_info=None)

    def _handle_generator_exception_before_raising(
        self, exception: BaseException
    ) -> None:
        if not self._has_tracking_data():
            return
        if not self._mark_span_finished():
            return

        try:
            exception_text = str(exception)
        except Exception:
            LOGGER.debug(
                "Failed to format tracked generator exception %s",
                type(exception).__name__,
                exc_info=True,
            )
            exception_text = f"<unformattable {type(exception).__name__}>"

        LOGGER.debug(
            "Exception raised from tracked generator: %s",
            exception_text,
            exc_info=True,
        )
        try:
            error_info: ErrorInfoDict = error_info_collector.collect(exception)
        except Exception:
            LOGGER.debug(
                "Failed to collect error info for tracked generator exception %s",
                type(exception).__name__,
                exc_info=True,
            )
            error_info = {
                "exception_type": type(exception).__name__,
                "traceback": "",
            }

        self._call_finally(output=None, error_info=error_info)


class SyncTrackedGenerator(BaseTrackedGenerator[YieldType]):
    def __init__(
        self,
        generator: Generator[YieldType, None, object],
        start_span_arguments: arguments_helpers.StartSpanParameters,
        opik_distributed_trace_headers: Optional[DistributedTraceHeadersDict],
        track_options: arguments_helpers.TrackOptions,
        finally_callback: FinishGeneratorCallback,
        opik_args_data: Optional[opik_args.OpikArgs] = None,
    ) -> None:
        super().__init__(
            start_span_arguments=start_span_arguments,
            opik_distributed_trace_headers=opik_distributed_trace_headers,
            track_options=track_options,
            finally_callback=finally_callback,
            opik_args_data=opik_args_data,
        )
        self._generator = generator

    def __iter__(self) -> "SyncTrackedGenerator":
        return self

    def __next__(self) -> YieldType:
        return self._resume(lambda: next(self._generator))

    # `send` and `throw` complete the generator protocol: `contextlib.contextmanager`
    # delivers an error raised in its `with` body through `throw()`.
    def send(self, value: Any) -> YieldType:
        return self._resume(lambda: self._generator.send(value))

    def throw(self, *args: Any) -> YieldType:
        return self._resume(lambda: self._generator.throw(*args))

    def _resume(self, step: Callable[[], YieldType]) -> YieldType:
        # Re-entering a finished span would pop the caller's span on exit.
        if self._span_finished:
            return step()

        try:
            self._iteration_started = True
            self._ensure_span_and_trace_created()

            with self._tracking_context():
                value = step()
                self._accumulated_values.append(value)
                return value
        except StopIteration:
            self._handle_stop_iteration_before_raising()
            raise
        except BaseException as exception:
            # StopIteration is handled above; catch BaseException so non-Exception
            # terminations still finalize the started span with error info.
            self._handle_generator_exception_before_raising(exception)
            raise

    def close(self) -> object:
        """Close the underlying generator and end the span.

        Mirrors `generator.close()`, so `contextlib.closing` and an explicit close
        both end the span of a generator that was not consumed to the end. Returns
        the underlying close result, which can be a value on Python 3.13 and later.
        A failure during cleanup is recorded on the span rather than lost behind a
        span that claims to have succeeded.
        """
        try:
            # Older Python type stubs declare close() as returning only None.
            close_generator: Callable[[], object] = self._generator.close
            # An ended span must not be pushed: popping it would also pop the
            # caller's span, which sits beneath it on the context.
            if not self._has_tracking_data() or self._span_finished:
                result = close_generator()
            else:
                # The generator's `finally` runs here, so it must see its own span
                # as current, as it does in `__next__`.
                with self._tracking_context():
                    result = close_generator()
        except BaseException as exception:
            self._handle_generator_exception_before_raising(exception)
            raise
        self._finalize_if_unfinished()
        return result

    def _finalize_at_exit(self) -> None:
        self.close()

    def __del__(self) -> None:
        # A generator dropped without being exhausted has its `close()` called by the
        # interpreter; this wrapper is a plain iterator, so it has to do the same for
        # itself or the span started in `__next__` is never ended. Going through
        # `close()` also records a failure in the generator's own cleanup.
        # The end time is stamped here, which can be later than when the caller
        # stopped iterating; an explicit `close()` gives an exact one.
        try:
            self._disable_flush_in_finalizer()
            self.close()
        except Exception:
            LOGGER.debug("Failed to close dropped tracked generator", exc_info=True)


class AsyncTrackedGenerator(BaseTrackedGenerator[YieldType]):
    def __init__(
        self,
        generator: AsyncGenerator[YieldType, None],
        start_span_arguments: arguments_helpers.StartSpanParameters,
        opik_distributed_trace_headers: Optional[DistributedTraceHeadersDict],
        track_options: arguments_helpers.TrackOptions,
        finally_callback: FinishGeneratorCallback,
        opik_args_data: Optional[opik_args.OpikArgs] = None,
    ) -> None:
        super().__init__(
            start_span_arguments=start_span_arguments,
            opik_distributed_trace_headers=opik_distributed_trace_headers,
            track_options=track_options,
            finally_callback=finally_callback,
            opik_args_data=opik_args_data,
        )
        self._generator = generator
        self._loop: Optional[asyncio.AbstractEventLoop] = None

    def __aiter__(self) -> "AsyncTrackedGenerator":
        return self

    async def __anext__(self) -> YieldType:
        return await self._resume(lambda: self._generator.__anext__())

    # `contextlib.asynccontextmanager` delivers an error raised in its `async with`
    # body through `athrow()`.
    async def asend(self, value: Any) -> YieldType:
        return await self._resume(lambda: self._generator.asend(value))

    async def athrow(self, *args: Any) -> YieldType:
        return await self._resume(lambda: self._generator.athrow(*args))

    async def _resume(self, step: Callable[[], Awaitable[YieldType]]) -> YieldType:
        if self._span_finished:
            return await step()

        try:
            self._iteration_started = True
            self._ensure_span_and_trace_created()
            if self._loop is None:
                self._loop = asyncio.get_running_loop()

            with self._tracking_context():
                value = await step()
                self._accumulated_values.append(value)
                return value
        except StopAsyncIteration:
            self._handle_stop_iteration_before_raising()
            raise
        except BaseException as exception:
            # StopAsyncIteration is handled above; catch BaseException so task
            # cancellation finalizes the started span instead of leaving it open.
            self._handle_generator_exception_before_raising(exception)
            raise

    async def aclose(self) -> None:
        """Close the underlying async generator and end the span.

        As with the sync wrapper, a failure during cleanup is recorded on the span
        instead of being replaced by a successful one.
        """
        try:
            if not self._has_tracking_data() or self._span_finished:
                await self._generator.aclose()
            else:
                with self._tracking_context():
                    await self._generator.aclose()
        except BaseException as exception:
            self._handle_generator_exception_before_raising(exception)
            raise
        self._finalize_if_unfinished()

    async def _aclose_quietly(self) -> None:
        try:
            await self.aclose()
        except Exception:
            LOGGER.debug("Failed to close dropped tracked generator", exc_info=True)

    def __del__(self) -> None:
        # As asyncio does for a dropped native async generator, schedule `aclose()`
        # on the loop it was iterated on, so the generator's own cleanup runs, and a
        # failure there is recorded, before the span is ended. Without a running
        # loop the generator cannot be closed, so only the span is ended.
        try:
            if self._span_finished or not self._has_tracking_data():
                return
            self._disable_flush_in_finalizer()
            loop = self._loop
            if loop is not None and loop.is_running():
                future = asyncio.run_coroutine_threadsafe(self._aclose_quietly(), loop)
                # asyncio.run() cancels pending tasks on shutdown, so the scheduled
                # close may never run; end the span in that case too.
                future.add_done_callback(lambda _: self._finalize_if_unfinished())
                return
            self._finalize_if_unfinished()
        except Exception:
            LOGGER.debug("Failed to close dropped tracked generator", exc_info=True)


def _register_exit_hook() -> None:
    global _exit_hook_registered
    if _exit_hook_registered:
        return
    with _exit_hook_lock:
        if _exit_hook_registered:
            return
        # Registered on first use, which is after Opik's own flush hook was
        # registered at import. atexit runs hooks in reverse order, so these spans
        # are ended before that flush.
        atexit.register(_finalize_unfinished_generators)
        _exit_hook_registered = True


def _finalize_unfinished_generators() -> None:
    """End the spans of tracked generators still alive at interpreter exit."""
    for generator in list(_UNFINISHED_GENERATORS):
        try:
            generator._finalize_at_exit()
        except Exception:
            LOGGER.debug("Failed to end span of tracked generator", exc_info=True)


def _try_aggregate_items(
    items: List[Any], generations_aggregator: Optional[Callable[[List[Any]], str]]
) -> str:
    if generations_aggregator is not None:
        try:
            output = generations_aggregator(items)
        except Exception:
            LOGGER.error(
                logging_messages.FAILED_TO_AGGREGATE_GENERATORS_YIELDED_VALUES_WITH_PROVIDED_AGGREGATOR_IN_TRACKED_FUNCTION,
                items,
                generations_aggregator,
                exc_info=True,
            )
            output = str(items)
    else:
        output = "".join([str(item) for item in items])

    return output
