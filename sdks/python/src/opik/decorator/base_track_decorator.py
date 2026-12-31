import abc
import asyncio
import collections.abc
import contextlib
import functools
import inspect
import logging
from typing import (
    Any,
    Awaitable,
    Callable,
    Dict,
    Generator,
    List,
    NamedTuple,
    Optional,
    Set,
    Tuple,
    Union,
)

from .. import context_storage, logging_messages, tracing_runtime_config
from ..api_objects import opik_client, span, trace
from ..runner import registry
from ..types import DistributedTraceHeadersDict, ErrorInfoDict, SpanType, TraceSource
from . import (
    arguments_helpers,
    error_info_collector,
    generator_wrappers,
    inspect_helpers,
    opik_args,
    span_creation_handler,
)

LOGGER = logging.getLogger(__name__)

TRACES_CREATED_BY_DECORATOR: Set[str] = set()


class TrackingStartOptions(NamedTuple):
    start_span_parameters: arguments_helpers.StartSpanParameters
    opik_args: Optional[opik_args.OpikArgs]
    opik_distributed_trace_headers: Optional[DistributedTraceHeadersDict]


class BaseTrackDecorator(abc.ABC):
    """
    For internal usage.

    All TrackDecorator instances share the same context and can be
    used together simultaneously.

    The following methods must be implemented in the subclass:
        * _start_span_inputs_preprocessor
        * _end_span_inputs_preprocessor
        * _generators_handler (the default implementation is provided but still needs to be called via `super()`)

    Overriding other methods of this class is not recommended.
    """

    def __init__(self) -> None:
        self.provider: Optional[str] = None
        """ Name of the LLM provider. Used in subclasses in integrations track decorators. """

    def track(
        self,
        name: Optional[Union[Callable, str]] = None,
        type: SpanType = "general",
        tags: Optional[List[str]] = None,
        metadata: Optional[Dict[str, Any]] = None,
        capture_input: bool = True,
        ignore_arguments: Optional[List[str]] = None,
        capture_output: bool = True,
        generations_aggregator: Optional[Callable[[List[Any]], Any]] = None,
        flush: bool = False,
        project_name: Optional[str] = None,
        create_duplicate_root_span: bool = True,
        entrypoint: bool = False,
        source: Optional[TraceSource] = None,
        environment: Optional[str] = None,
    ) -> Union[Callable, Callable[[Callable], Callable]]:
        """
        Decorator to track the execution of a function.

        Can be used as @track or @track().

        Args:
            name: The name of the span.
            type: The type of the span.
            tags: Tags to associate with the span.
            metadata: Metadata to associate with the span.
            capture_input: Whether to capture the input arguments.
            ignore_arguments: The list of the arguments NOT to include into span/trace inputs.
            capture_output: Whether to capture the output result. Output set
                explicitly via `opik_context.update_current_span`/`update_current_trace`
                during the call is kept as is, and the return value is not logged there.
            generations_aggregator: Function to aggregate generation results.
            flush: Whether to flush the client after logging.
                A generator that is dropped before it finishes is sent in the
                background instead; call its `close()` to flush right away.
            project_name: The name of the project to log data.
            create_duplicate_root_span: Whether to create a root span duplicating the root trace data.
            source: The source of the trace.
            entrypoint: Whether the decorated function is an entrypoint. Marked
                agents are collected for the Opik UI's agent view, which currently
                renders the first registered entrypoint only.
            environment: The environment in which the trace was created, e.g. 'production'
                or 'development'. Defaults to the configured environment when not set.

        Returns:
            Callable: The decorated function(if used without parentheses)
                or the decorator function (if used with parentheses).

        Note:
            You can use this decorator to track nested functions, Opik will automatically create
            a trace and correctly span nested function calls.

            This decorator can be used to track both synchronous and asynchronous functions,
            and also synchronous and asynchronous generators.
            It automatically detects the function type and applies the appropriate tracking logic.

            Tracing is checked only once at the start of the call; a call that
            began while tracing was enabled will still be logged even if
            tracing is disabled before it returns.
        """

        track_options = arguments_helpers.TrackOptions(
            name=None,
            type=type,
            tags=tags,
            metadata=metadata,
            capture_input=capture_input,
            ignore_arguments=ignore_arguments,
            capture_output=capture_output,
            generations_aggregator=generations_aggregator,
            flush=flush,
            project_name=project_name,
            create_duplicate_root_span=create_duplicate_root_span,
            source=source,
            environment=environment,
        )

        if callable(name):
            # Decorator was used without '()'. It means that decorated function
            # automatically passed as the first argument of 'track' function - name
            func = name
            return self._decorate(
                func=func,
                track_options=track_options,
            )

        track_options.name = name

        def decorator(func: Callable) -> Callable:
            wrapped = self._decorate(
                func=func,
                track_options=track_options,
            )
            if entrypoint:
                _apply_entrypoint(func, wrapped, track_options)
            return wrapped

        return decorator

    def _decorate(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
    ) -> Callable:
        """
        Tracking strategies:

            * Regular sync and async functions/methods: start the span when the
        function is called, end the span when the function is finished. While the
        function is working, the span is kept in opik context, so it can be a parent for the
        spans created by nested tracked functions.

            * Generators and async generators: start the span when the generator started
        yielding values, end the trace when the generator finished yielding values.
        Span is kept in the opik context only while __next__ or __anext__ method is working.
        It means that the span can be a parent only for spans created by tracked functions
        called inside __next__ or __anext__.

            * Sync and async functions that return a stream or stream manager object
        recognizable by `_streams_handler`: span is started when the function is called,
        finished when the stream chunks are exhausted. Span is NOT kept inside the opik context.
        So these spans can't be parents for other spans. This is usually the case LLM API calls
        with `stream=True`.
        """
        # Idempotency: skip re-decoration if already tracked
        if hasattr(func, "opik_tracked") and func.opik_tracked:  # type: ignore
            return func

        if inspect.isgeneratorfunction(func):
            return self._tracked_sync_generator(func=func, track_options=track_options)

        if inspect.isasyncgenfunction(func):
            return self._tracked_async_generator(
                func=func,
                track_options=track_options,
            )

        if inspect.iscoroutinefunction(func):
            return self._tracked_async(
                func=func,
                track_options=track_options,
            )

        return self._tracked_sync(
            func=func,
            track_options=track_options,
        )

    def _prepare_tracking_start_options(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> TrackingStartOptions:
        opik_distributed_trace_headers = (
            arguments_helpers.extract_distributed_trace_headers(kwargs)
        )

        opik_args_ = None
        try:
            opik_args_ = opik_args.extract_opik_args(kwargs, func)

            start_span_arguments = self._start_span_inputs_preprocessor(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            )

            # Apply opik_args to start span arguments
            start_span_arguments = opik_args.apply_opik_args_to_start_span_params(
                params=start_span_arguments,
                opik_args=opik_args_,
            )
        except Exception as exception:
            LOGGER.error(
                logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_CREATION_FOR_TRACKED_FUNCTION,
                inspect_helpers.get_function_name(func),
                (args, kwargs),
                str(exception),
                exc_info=True,
            )

            start_span_arguments = arguments_helpers.StartSpanParameters(
                name=inspect_helpers.get_function_name(func),
                type=track_options.type,
                tags=track_options.tags,
                metadata=track_options.metadata,
                project_name=track_options.project_name,
            )

        return TrackingStartOptions(
            start_span_arguments, opik_args_, opik_distributed_trace_headers
        )

    def _tracked_sync_generator(
        self, func: Callable, track_options: arguments_helpers.TrackOptions
    ) -> Callable:
        @functools.wraps(func)
        def wrapper(*args, **kwargs) -> Any:  # type: ignore
            if not tracing_runtime_config.is_tracing_active():
                _remove_tracking_kwargs(func, kwargs)
                return func(*args, **kwargs)

            track_start_options = self._prepare_tracking_start_options(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            )

            try:
                result = generator_wrappers.SyncTrackedGenerator(
                    func(*args, **kwargs),
                    start_span_arguments=track_start_options.start_span_parameters,
                    opik_distributed_trace_headers=track_start_options.opik_distributed_trace_headers,
                    track_options=track_options,
                    finally_callback=self._after_call,
                    opik_args_data=track_start_options.opik_args,
                )
                return result
            except Exception as exception:
                LOGGER.debug(
                    logging_messages.EXCEPTION_RAISED_FROM_TRACKED_FUNCTION,
                    inspect_helpers.get_function_name(func),
                    (args, kwargs),
                    str(exception),
                    exc_info=True,
                )
                raise exception

        wrapper.opik_tracked = True  # type: ignore

        return wrapper

    def _tracked_async_generator(
        self, func: Callable, track_options: arguments_helpers.TrackOptions
    ) -> Callable:
        @functools.wraps(func)
        def wrapper(*args, **kwargs) -> Any:  # type: ignore
            if not tracing_runtime_config.is_tracing_active():
                _remove_tracking_kwargs(func, kwargs)
                return func(*args, **kwargs)

            track_start_options = self._prepare_tracking_start_options(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            )

            try:
                result = generator_wrappers.AsyncTrackedGenerator(
                    func(*args, **kwargs),
                    start_span_arguments=track_start_options.start_span_parameters,
                    opik_distributed_trace_headers=track_start_options.opik_distributed_trace_headers,
                    track_options=track_options,
                    finally_callback=self._after_call,
                    opik_args_data=track_start_options.opik_args,
                )
                return result
            except Exception as exception:
                LOGGER.debug(
                    logging_messages.EXCEPTION_RAISED_FROM_TRACKED_FUNCTION,
                    inspect_helpers.get_function_name(func),
                    (args, kwargs),
                    str(exception),
                    exc_info=True,
                )
                raise exception

        wrapper.opik_tracked = True  # type: ignore

        return wrapper

    def _tracked_sync(
        self, func: Callable, track_options: arguments_helpers.TrackOptions
    ) -> Callable:
        @functools.wraps(func)
        def wrapper(*args, **kwargs) -> Any:  # type: ignore
            if not tracing_runtime_config.is_tracing_active():
                _remove_tracking_kwargs(func, kwargs)
                return func(*args, **kwargs)
            should_process_span_data = self._before_call(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            )

            result = None
            error_info: Optional[ErrorInfoDict] = None
            func_exception = None
            try:
                result = func(*args, **kwargs)
            except Exception as exception:
                error_info, func_exception = _record_call_exception(
                    func, args, kwargs, exception
                )

            if func_exception is None:
                handed_over = self._hand_over_stream_or_generator(
                    result=result,
                    track_options=track_options,
                    should_process_span_data=should_process_span_data,
                )
                if handed_over is not None:
                    return handed_over

                if inspect.iscoroutine(result) or isinstance(result, _TrackedAwaitable):
                    return self._wrap_awaitable_result(
                        awaitable=result,
                        func=func,
                        args=args,
                        kwargs=kwargs,
                        track_options=track_options,
                        should_process_span_data=should_process_span_data,
                    )

            return self._finish_tracked_call(
                result=result,
                error_info=error_info,
                func_exception=func_exception,
                track_options=track_options,
                should_process_span_data=should_process_span_data,
            )

        wrapper.opik_tracked = True  # type: ignore

        return wrapper

    def _tracked_async(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
    ) -> Callable:
        @functools.wraps(func)
        async def wrapper(*args, **kwargs) -> Any:  # type: ignore
            if not tracing_runtime_config.is_tracing_active():
                _remove_tracking_kwargs(func, kwargs)
                return await func(*args, **kwargs)
            should_process_span_data = self._before_call(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            )
            result = None
            error_info: Optional[ErrorInfoDict] = None
            func_exception = None
            try:
                result = await func(*args, **kwargs)
            except Exception as exception:
                error_info, func_exception = _record_call_exception(
                    func, args, kwargs, exception
                )

            if func_exception is None:
                handed_over = self._hand_over_stream_or_generator(
                    result=result,
                    track_options=track_options,
                    should_process_span_data=should_process_span_data,
                )
                if handed_over is not None:
                    return handed_over

            return self._finish_tracked_call(
                result=result,
                error_info=error_info,
                func_exception=func_exception,
                track_options=track_options,
                should_process_span_data=should_process_span_data,
            )

        wrapper.opik_tracked = True  # type: ignore
        return wrapper

    def _hand_over_stream_or_generator(
        self,
        *,
        result: Any,
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool,
    ) -> Optional[Any]:
        # Must run while this call's span/trace are still on the context stack so
        # handlers that call pop_end_candidates() can claim ownership. Stream handlers
        # require an active span (create_duplicate_root_span=False omits the span).
        if should_process_span_data:
            stream_or_stream_manager = self._streams_handler(
                result,
                track_options.capture_output,
                track_options.generations_aggregator,
            )
            if stream_or_stream_manager is not None:
                return stream_or_stream_manager

        return self._track_returned_generator(
            result, track_options, should_process_span_data
        )

    def _finish_tracked_call(
        self,
        *,
        result: Any,
        error_info: Optional[ErrorInfoDict],
        func_exception: Optional[BaseException],
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool,
        span_data_to_end: Optional[span.SpanData] = None,
        trace_data_to_end: Optional[trace.TraceData] = None,
    ) -> Any:
        self._after_call(
            output=result,
            error_info=error_info,
            capture_output=track_options.capture_output,
            generators_span_to_end=span_data_to_end,
            generators_trace_to_end=trace_data_to_end,
            flush=track_options.flush,
            should_process_span_data=should_process_span_data,
        )
        if func_exception is not None:
            raise func_exception
        return result

    def _wrap_awaitable_result(
        self,
        awaitable: Awaitable[Any],
        func: Callable,
        args: Tuple,
        kwargs: Dict[str, Any],
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool,
    ) -> Awaitable[Any]:
        # Detach the span/trace pushed before func() ran so sibling calls
        # created before awaiting (e.g. asyncio.gather(f(1), f(2))) do not
        # inherit this call's context; re-attach inside the coroutine when awaited.
        if should_process_span_data:
            span_data_to_end: Optional[span.SpanData]
            span_data_to_end, trace_data_to_end = pop_end_candidates()
        else:
            span_data_to_end = None
            trace_data_to_end = pop_end_candidate_trace_data()

        return _TrackedAwaitable(
            awaitable=awaitable,
            decorator=self,
            func=func,
            args=args,
            kwargs=kwargs,
            track_options=track_options,
            should_process_span_data=should_process_span_data,
            span_data_to_end=span_data_to_end,
            trace_data_to_end=trace_data_to_end,
        )

    def _track_returned_generator(
        self,
        result: Any,
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool = True,
    ) -> Optional[Any]:
        """
        Hand the span started for this call to a generator the function returned.

        A generator function behind `functools.wraps` is decorated as a regular
        function, so the span would otherwise end when the wrapper returns the
        generator object and log `<generator object ...>`. Detecting at call time
        (after `_streams_handler`) keeps context managers and stream wrappers
        unchanged: they do not return a raw generator.

        Returns None when `result` is not a generator, or when this call owns
        nothing to hand over; the call is then ended as a regular call. A tracking
        failure is logged, and the raw `result` is returned.
        """
        if not inspect.isgenerator(result) and not inspect.isasyncgen(result):
            return None

        span_before = context_storage.top_span_data()
        trace_before = context_storage.get_trace_data()
        try:
            return self.__track_returned_generator_unsafe(
                result, track_options, should_process_span_data
            )
        except Exception as exception:
            LOGGER.error(
                logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_FINALIZATION_FOR_TRACKED_FUNCTION,
                result,
                str(exception),
                exc_info=True,
            )
            self._release_context_after_failed_generator_handover(
                should_process_span_data, span_before, trace_before
            )
            return result

    def _release_context_after_failed_generator_handover(
        self,
        should_process_span_data: bool,
        span_before: Optional[span.SpanData],
        trace_before: Optional[trace.TraceData],
    ) -> None:
        """Take this call's span/trace off the context if the failed handover left it there."""
        try:
            if should_process_span_data:
                if (
                    span_before is not None
                    and context_storage.top_span_data() is span_before
                ):
                    context_storage.pop_span_data(ensure_id=span_before.id)
                    context_storage.release_context_project_name_if_owner(
                        span_before.id
                    )
                    if trace_before is not None:
                        _pop_decorator_owned_trace(trace_before)
            else:
                if trace_before is not None:
                    _pop_decorator_owned_trace(trace_before)
        except Exception as exception:
            LOGGER.error(
                logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_FINALIZATION_FOR_TRACKED_FUNCTION,
                None,
                str(exception),
                exc_info=True,
            )

    def __track_returned_generator_unsafe(
        self,
        result: Any,
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool,
    ) -> Optional[generator_wrappers.BaseTrackedGenerator]:
        span_data: Optional[span.SpanData]
        if should_process_span_data:
            span_data, trace_data = pop_end_candidates()
        else:
            # Top-level call with create_duplicate_root_span=False: only the trace is
            # on the context, the root span was never added and must not be logged.
            # The generator ends the trace when it finishes, without a span.
            span_data = None
            trace_data = pop_end_candidate_trace_data()
            if trace_data is None:
                # Nothing of this call is owned here; end it as a regular call.
                return None

        # Once a span or trace is attached, the wrapper never reads these arguments.
        start_span_arguments = arguments_helpers.StartSpanParameters(
            name=track_options.name or "",
            type=track_options.type,
        )
        tracked: generator_wrappers.BaseTrackedGenerator
        if inspect.isgenerator(result):
            tracked = generator_wrappers.SyncTrackedGenerator(
                generator=result,
                start_span_arguments=start_span_arguments,
                opik_distributed_trace_headers=None,
                track_options=track_options,
                finally_callback=self._after_call,
            )
        else:
            tracked = generator_wrappers.AsyncTrackedGenerator(
                generator=result,
                start_span_arguments=start_span_arguments,
                opik_distributed_trace_headers=None,
                track_options=track_options,
                finally_callback=self._after_call,
            )
        if span_data is None:
            tracked.attach_started_trace(trace_data)
        else:
            tracked.attach_started_span(span_data, trace_data)
        return tracked

    def _before_call(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> bool:
        try:
            return self.__before_call_unsafe(
                func=func,
                track_options=track_options,
                args=args,
                kwargs=kwargs,
            ).should_process_span_data
        except Exception as exception:
            LOGGER.error(
                logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_CREATION_FOR_TRACKED_FUNCTION,
                inspect_helpers.get_function_name(func),
                (args, kwargs),
                str(exception),
                exc_info=True,
            )
        return False

    def __before_call_unsafe(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> span_creation_handler.SpanCreationResult:
        track_start_options = self._prepare_tracking_start_options(
            func=func,
            track_options=track_options,
            args=args,
            kwargs=kwargs,
        )

        return add_start_candidates(
            start_span_parameters=track_start_options.start_span_parameters,
            opik_distributed_trace_headers=track_start_options.opik_distributed_trace_headers,
            opik_args_data=track_start_options.opik_args,
            tracing_active=tracing_runtime_config.is_tracing_active(),
            create_duplicate_root_span=track_options.create_duplicate_root_span,
            source=track_options.source,
        )

    def _after_call(
        self,
        output: Optional[Any],
        error_info: Optional[ErrorInfoDict],
        capture_output: bool,
        generators_span_to_end: Optional[span.SpanData] = None,
        generators_trace_to_end: Optional[trace.TraceData] = None,
        flush: bool = False,
        should_process_span_data: bool = True,
        *,
        end_handed_over_trace_only: bool = False,
    ) -> None:
        try:
            self.__after_call_unsafe(
                output=output,
                error_info=error_info,
                capture_output=capture_output,
                generators_span_to_end=generators_span_to_end,
                generators_trace_to_end=generators_trace_to_end,
                flush=flush,
                should_process_span_data=should_process_span_data,
                end_handed_over_trace_only=end_handed_over_trace_only,
            )
        except Exception as exception:
            LOGGER.error(
                logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_FINALIZATION_FOR_TRACKED_FUNCTION,
                output,
                str(exception),
                exc_info=True,
            )

    def __after_call_unsafe(
        self,
        output: Optional[Any],
        error_info: Optional[ErrorInfoDict],
        capture_output: bool,
        generators_span_to_end: Optional[span.SpanData],
        generators_trace_to_end: Optional[trace.TraceData],
        flush: bool,
        should_process_span_data: bool,
        *,
        end_handed_over_trace_only: bool = False,
    ) -> None:
        span_data_to_end: Optional[span.SpanData] = None
        if end_handed_over_trace_only:
            # A generator that owns only its trace (top-level call with
            # create_duplicate_root_span=False) hands over no span.
            span_data_to_end, trace_data_to_end = (
                generators_span_to_end,
                generators_trace_to_end,
            )
            should_process_span_data = span_data_to_end is not None
        elif generators_span_to_end is None and generators_trace_to_end is None:
            if should_process_span_data:
                # the span data must be present in the context stack, otherwise something is wrong
                span_data_to_end, trace_data_to_end = pop_end_candidates()
            else:
                # the span data is not in the context, only the root trace data there
                trace_data_to_end = pop_end_candidate_trace_data()
        else:
            span_data_to_end, trace_data_to_end = (
                generators_span_to_end,
                generators_trace_to_end,
            )

        if output is not None:
            if should_process_span_data and span_data_to_end is not None:
                # create end arguments from current span data only if appropriate
                try:
                    end_arguments = self._end_span_inputs_preprocessor(
                        output=output,
                        capture_output=capture_output,
                        current_span_data=span_data_to_end,
                    )
                except Exception as e:
                    LOGGER.error(
                        logging_messages.UNEXPECTED_EXCEPTION_ON_SPAN_FINALIZATION_FOR_TRACKED_FUNCTION,
                        output,
                        str(e),
                        exc_info=True,
                    )

                    end_arguments = arguments_helpers.EndSpanParameters(
                        output={"output": output}
                    )
            else:
                # just use output as end arguments
                end_arguments = arguments_helpers.EndSpanParameters(
                    output={"output": output}
                )
        else:
            end_arguments = arguments_helpers.EndSpanParameters(error_info=error_info)

        client = opik_client.get_global_client()

        # Output already on the span/trace was set by the user via opik_context
        # during the call. It is final, so the captured return value is not applied.
        if should_process_span_data and span_data_to_end is not None:
            # save span data only if appropriate
            span_ignore_keys = [] if span_data_to_end.output is None else ["output"]
            span_data_to_end.init_end_time().update(
                **end_arguments.to_kwargs(ignore_keys=span_ignore_keys),
            )
            client.__internal_api__span__(**span_data_to_end.as_parameters)

        if trace_data_to_end is not None:
            trace_ignore_keys = ["usage", "model", "provider"]
            if trace_data_to_end.output is not None:
                trace_ignore_keys.append("output")
            trace_data_to_end.init_end_time().update(
                **end_arguments.to_kwargs(ignore_keys=trace_ignore_keys),
            )

            client.__internal_api__trace__(**trace_data_to_end.as_parameters)

        if flush:
            client.flush()

    @abc.abstractmethod
    def _streams_handler(
        self,
        output: Any,
        capture_output: bool,
        generations_aggregator: Optional[Callable[[List[Any]], str]],
    ) -> Optional[Any]:
        """
        Subclasses must override this method to customize stream-like objects handling.
        Stream objects are usually the objects returned by LLM providers when invoking their API with
        `stream=True` option.

        Opik's approach for such stream objects is to start the span when the API call is made and
        finish the span when the stream chunks are exhausted.
        """

        NO_STREAM_DETECTED = None

        return NO_STREAM_DETECTED

    @abc.abstractmethod
    def _start_span_inputs_preprocessor(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> arguments_helpers.StartSpanParameters:
        """
        Subclasses must override this method to customize generating
        span/trace parameters from the function input arguments
        """
        pass

    @abc.abstractmethod
    def _end_span_inputs_preprocessor(
        self,
        output: Optional[Any],
        capture_output: bool,
        current_span_data: span.SpanData,
    ) -> arguments_helpers.EndSpanParameters:
        """
        Subclasses must override this method to customize generating
        span/trace parameters from the function return value
        """
        pass


def _record_call_exception(
    func: Callable,
    args: Tuple,
    kwargs: Dict[str, Any],
    exception: BaseException,
) -> Tuple[ErrorInfoDict, BaseException]:
    LOGGER.debug(
        logging_messages.EXCEPTION_RAISED_FROM_TRACKED_FUNCTION,
        inspect_helpers.get_function_name(func),
        (args, kwargs),
        str(exception),
        exc_info=True,
    )
    return error_info_collector.collect(exception), exception


@contextlib.contextmanager
def _temporary_awaitable_context(
    span_data: Optional[span.SpanData],
    trace_data: Optional[trace.TraceData],
) -> Generator[None, None, None]:
    if span_data is None and trace_data is None:
        yield
        return

    original_trace = context_storage.get_trace_data()
    if trace_data is not None:
        context_storage.set_trace_data(trace_data)
        # Re-mark decorator ownership so stream/generator handover running inside
        # this block can still claim the trace via pop_end_candidate_trace_data().
        TRACES_CREATED_BY_DECORATOR.add(trace_data.id)

    project_name = (
        span_data.project_name
        if span_data is not None and span_data.project_name is not None
        else (trace_data.project_name if trace_data is not None else None)
    )
    project_token = (
        context_storage.get_current_context_instance()._raw_set_context_project_name(
            project_name
        )
        if project_name is not None
        else None
    )
    if span_data is not None:
        context_storage.add_span_data(span_data)

    try:
        yield
    finally:
        # Guard pop with ensure_id so a stream/generator handover that already
        # popped span_data cannot pop an enclosing caller span on exit.
        if span_data is not None:
            context_storage.pop_span_data(ensure_id=span_data.id)
        if trace_data is not None:
            TRACES_CREATED_BY_DECORATOR.discard(trace_data.id)
        context_storage.set_trace_data(original_trace)
        if project_token is not None:
            context_storage.get_current_context_instance()._raw_reset_context_project_name(
                project_token
            )


class _TrackedAwaitable(collections.abc.Coroutine):
    """Coroutine wrapper for detached tracked awaitables returned by sync wrappers.

    Restores caller context around execution, finalizes the span/trace even on
    ``BaseException`` / ``asyncio.CancelledError``, and finalizes if closed or
    dropped before execution begins.
    """

    def __init__(
        self,
        *,
        awaitable: Awaitable[Any],
        decorator: BaseTrackDecorator,
        func: Callable,
        args: Tuple,
        kwargs: Dict[str, Any],
        track_options: arguments_helpers.TrackOptions,
        should_process_span_data: bool,
        span_data_to_end: Optional[span.SpanData],
        trace_data_to_end: Optional[trace.TraceData],
    ) -> None:
        self._awaitable = awaitable
        self._decorator = decorator
        self._func = func
        self._args = args
        self._kwargs = kwargs
        self._track_options = track_options
        self._should_process_span_data = should_process_span_data
        self._span_data_to_end = span_data_to_end
        self._trace_data_to_end = trace_data_to_end
        self._coro: Optional[Any] = None
        self._finished = False

    def _ensure_coro(self) -> Any:
        if self._coro is None:
            self._coro = self._run()
        return self._coro

    def _finalize(
        self,
        *,
        result: Any,
        error_info: Optional[ErrorInfoDict],
        func_exception: Optional[BaseException],
    ) -> Any:
        if self._finished:
            if func_exception is not None:
                raise func_exception
            return result
        self._finished = True
        if self._trace_data_to_end is not None:
            TRACES_CREATED_BY_DECORATOR.discard(self._trace_data_to_end.id)
        return self._decorator._finish_tracked_call(
            result=result,
            error_info=error_info,
            func_exception=func_exception,
            track_options=self._track_options,
            should_process_span_data=self._should_process_span_data,
            span_data_to_end=self._span_data_to_end,
            trace_data_to_end=self._trace_data_to_end,
        )

    async def _run(self) -> Any:
        result = None
        error_info: Optional[ErrorInfoDict] = None
        func_exception: Optional[BaseException] = None
        handed_over: Optional[Any] = None

        with _temporary_awaitable_context(
            self._span_data_to_end, self._trace_data_to_end
        ):
            try:
                result = await self._awaitable
            except BaseException as exception:
                error_info, func_exception = _record_call_exception(
                    self._func, self._args, self._kwargs, exception
                )
            else:
                handed_over = self._decorator._hand_over_stream_or_generator(
                    result=result,
                    track_options=self._track_options,
                    should_process_span_data=self._should_process_span_data,
                )
                if handed_over is not None:
                    self._finished = True

        if handed_over is not None:
            return handed_over

        return self._finalize(
            result=result,
            error_info=error_info,
            func_exception=func_exception,
        )

    def send(self, value: Any) -> Any:
        return self._ensure_coro().send(value)

    def throw(self, *args: Any) -> Any:
        return self._ensure_coro().throw(*args)

    def close(self) -> None:
        try:
            if self._coro is not None:
                self._coro.close()
            else:
                close_fn = getattr(self._awaitable, "close", None)
                if callable(close_fn):
                    close_fn()
        finally:
            if not self._finished:
                self._finalize(
                    result=None,
                    error_info=error_info_collector.collect(asyncio.CancelledError()),
                    func_exception=None,
                )

    def __await__(self) -> Generator[Any, None, Any]:
        return self._ensure_coro().__await__()

    def __del__(self) -> None:
        try:
            if not self._finished:
                self.close()
        except Exception:
            LOGGER.debug("Failed to close dropped tracked awaitable", exc_info=True)


def _apply_entrypoint(
    original_func: Callable,
    wrapped_func: Callable,
    track_options: "arguments_helpers.TrackOptions",
) -> None:
    agent_name = track_options.name or original_func.__name__
    agent_project = track_options.project_name or "default"
    params = registry.extract_params(original_func)
    docstring = inspect.getdoc(original_func) or ""

    registry.register(
        name=agent_name,
        func=wrapped_func,
        project=agent_project,
        params=params,
        docstring=docstring,
    )

    from ..runner.activate import activate_runner

    activate_runner()


def _remove_tracking_kwargs(func: Callable, kwargs: Dict[str, Any]) -> None:
    # With tracing disabled nothing reads these keyword arguments, so they are
    # dropped without parsing; opik_args stays when the tracked function declares it.
    arguments_helpers.extract_distributed_trace_headers(kwargs)
    if "opik_args" not in kwargs:
        return
    try:
        declares_opik_args = "opik_args" in inspect.signature(func).parameters
    except (ValueError, TypeError):
        declares_opik_args = False
    if not declares_opik_args:
        kwargs.pop("opik_args", None)


def pop_end_candidates() -> Tuple[span.SpanData, Optional[trace.TraceData]]:
    """
    Pops span and trace (if trace exists) data created by @track decorator
    from the current context, returns popped objects.

    Decorator can't attach any child objects to the popped ones because
    they are no longer in the context stack.
    """
    span_data_to_end = context_storage.pop_span_data()
    assert span_data_to_end is not None, (
        "When pop_end_candidates is called, top span data must not be None. Otherwise something is wrong."
    )

    context_storage.release_context_project_name_if_owner(span_data_to_end.id)

    trace_data_to_end = pop_end_candidate_trace_data()
    return span_data_to_end, trace_data_to_end


def _pop_decorator_owned_trace(
    expected_trace: Optional[trace.TraceData] = None,
) -> Optional[trace.TraceData]:
    # Pops the current trace if the decorator created it and no span is on the context;
    # if `expected_trace` is given, the current trace must be that very object.
    current_trace = context_storage.get_trace_data()
    if (
        context_storage.span_data_stack_empty()
        and current_trace is not None
        and (expected_trace is None or current_trace is expected_trace)
        and current_trace.id in TRACES_CREATED_BY_DECORATOR
    ):
        trace_data_to_end = context_storage.pop_trace_data(ensure_id=current_trace.id)
        TRACES_CREATED_BY_DECORATOR.discard(current_trace.id)
        context_storage.release_context_project_name_if_owner(current_trace.id)
        return trace_data_to_end

    return None


def pop_end_candidate_trace_data() -> Optional[trace.TraceData]:
    """
    Pops the most recently created trace data from the stack if it meets specific criteria.

    This function checks whether the context storage's span data stack is empty, and if so, it attempts
    to pop and return the most recently created trace data associated with the context. The trace data
    is only removed if its ID is part of a predefined set of trace IDs created using a decorator. If the
    criteria are not met, None is returned.

    Note: Decorator can't attach any child objects to the popped ones because
    they are no longer in the context stack.

    Returns:
        The trace data popped from the stack if the criteria are met;
        otherwise, None.
    """
    return _pop_decorator_owned_trace()


def _try_acquire_project_name(
    span_creation_result: span_creation_handler.SpanCreationResult,
) -> None:
    if span_creation_result.should_process_span_data:
        span_data = span_creation_result.span_data
        if span_data.project_name is not None:
            context_storage.try_acquire_context_project_name(
                span_data.project_name, span_data.id
            )
    elif span_creation_result.trace_data is not None:
        trace_data = span_creation_result.trace_data
        if trace_data.project_name is not None:
            context_storage.try_acquire_context_project_name(
                trace_data.project_name, trace_data.id
            )


def add_start_candidates(
    start_span_parameters: arguments_helpers.StartSpanParameters,
    opik_distributed_trace_headers: Optional[DistributedTraceHeadersDict],
    opik_args_data: Optional[opik_args.OpikArgs],
    tracing_active: bool,
    create_duplicate_root_span: bool,
    source: Optional[TraceSource],
) -> span_creation_handler.SpanCreationResult:
    """
    Handles the creation and registration of a new start span and trace while respecting the
    tracing context based on given parameters. It also applies relevant arguments
    to the trace if it was created and handles client logging if the tracing is active.

    Args:
        start_span_parameters: The parameters used to start the span, including the
            span name and other configurations.
        opik_distributed_trace_headers: Optional headers for distributed tracing, which
            are passed to the span creation process.
        opik_args_data : Optional additional arguments that can be applied to the trace
            data after the span is created.
        tracing_active: A boolean indicating whether a tracing is active.
        create_duplicate_root_span: A boolean indicating whether to create a root span along with the root trace
            and duplicating its data.
        source: The source of the trace, which determines how the trace is created.

    Returns:
        The result of the span creation, including the span and trace data.
    """
    preset_trace_id = None
    if opik_args_data and opik_args_data.trace_args and opik_args_data.trace_args.id:
        preset_trace_id = opik_args_data.trace_args.id

    span_creation_result = span_creation_handler.create_span_respecting_context(
        start_span_arguments=start_span_parameters,
        distributed_trace_headers=opik_distributed_trace_headers,
        should_create_duplicate_root_span=create_duplicate_root_span,
        preset_trace_id=preset_trace_id,
        source=source,
    )
    if span_creation_result.should_process_span_data:
        context_storage.add_span_data(span_creation_result.span_data)

        if tracing_active:
            client = opik_client.get_global_client()

            if client.config.log_start_trace_span:
                _send_start_message(
                    client.__internal_api__span__,
                    span_creation_result.span_data.as_start_parameters,
                )
    else:
        _show_root_span_not_created_warning_if_needed(
            start_span_parameters=start_span_parameters,
            tracing_active=tracing_active,
            should_process_span_data=span_creation_result.should_process_span_data,
        )

    if span_creation_result.trace_data is not None:
        add_start_trace_candidate(
            trace_data=span_creation_result.trace_data,
            opik_args_data=opik_args_data,
            tracing_active=tracing_active,
        )

    _try_acquire_project_name(span_creation_result)

    return span_creation_result


def add_start_trace_candidate(
    trace_data: trace.TraceData,
    opik_args_data: Optional[opik_args.OpikArgs],
    tracing_active: bool,
) -> None:
    """
    Adds a start trace candidate to the current context storage and updates
    it with the given Opik arguments if applicable.

    This function initializes the trace data in the current context and
    tracks its creation. It also applies provided Opik argument modifications
    to the trace and logs the start trace span in the client if tracing is
    active and logging is enabled.

    Args:
        trace_data: The trace data object to be added and initialized in the
            current context storage. It contains details about the trace.
        opik_args_data: Optional OpikArgs object containing additional data
            to be applied to the trace. This may include configurations
            that modify or enrich the trace data.
        tracing_active: A boolean indicating whether a tracing is active.
    """
    context_storage.set_trace_data(trace_data)
    TRACES_CREATED_BY_DECORATOR.add(trace_data.id)

    # Handle thread_id and trace updates after span/trace creation
    opik_args.apply_opik_args_to_trace(opik_args=opik_args_data, trace_data=trace_data)

    if not tracing_active:
        return

    client = opik_client.get_global_client()
    if client.config.log_start_trace_span:
        _send_start_message(
            client.__internal_api__trace__, trace_data.as_start_parameters
        )


def _send_start_message(
    send: Callable[..., Any], start_parameters: Dict[str, Any]
) -> None:
    # The span or trace is already on the context, so a failed start message must not
    # escape. Raising here would skip _after_call and leave it there for later calls.
    try:
        send(**start_parameters)
    except Exception as exception:
        LOGGER.error(
            logging_messages.UNEXPECTED_EXCEPTION_ON_START_MESSAGE,
            start_parameters.get("name"),
            str(exception),
            exc_info=True,
        )


def _show_root_span_not_created_warning_if_needed(
    start_span_parameters: arguments_helpers.StartSpanParameters,
    tracing_active: bool,
    should_process_span_data: bool,
) -> None:
    if not tracing_active:
        return

    user_provided_span_type_will_be_lost = (
        not should_process_span_data and start_span_parameters.type in ["llm", "tool"]
    )
    if user_provided_span_type_will_be_lost:
        LOGGER.warning(
            "The root span '%s' of type '%s' will not be created because "
            "its creation was explicitly disabled along with the root trace.",
            start_span_parameters.name,
            start_span_parameters.type,
        )
