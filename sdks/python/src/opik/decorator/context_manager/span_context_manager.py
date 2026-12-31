import logging
from contextlib import contextmanager
from typing import Optional, Dict, Any, List, Generator, TypeVar

from opik.api_objects import span, opik_client
from opik.types import SpanType
from opik import context_storage
from .. import arguments_helpers, base_track_decorator, error_info_collector

LOGGER = logging.getLogger(__name__)

_T = TypeVar("_T")


def _span_value_or_argument(span_value: Optional[_T], argument_value: _T) -> _T:
    """Prefer a value written on the span, including an empty one.

    ``None`` means the field was never set, so the argument passed to
    ``start_as_current_span`` still applies. An empty dict, list, or string is
    a real write: ``span_value or argument_value`` would discard it and put the
    original argument back on the logged span and trace.
    """
    if span_value is None:
        return argument_value
    return span_value


@contextmanager
def start_as_current_span(
    name: str,
    type: SpanType = "general",
    input: Optional[Dict[str, Any]] = None,
    output: Optional[Dict[str, Any]] = None,
    tags: Optional[List[str]] = None,
    metadata: Optional[Dict[str, Any]] = None,
    project_name: Optional[str] = None,
    model: Optional[str] = None,
    provider: Optional[str] = None,
    flush: bool = False,
    **kwargs: Dict[str, Any],
) -> Generator[span.SpanData, Any, None]:
    """
    A context manager for starting and managing a span and parent trace.

    This function creates a span and parent trace (if missing) with input parameters, processes outputs,
    handles errors, and ensures the span/trace data is saved and flushed at the end of its lifecycle.
    It integrates distributed tracing headers and allows additional metadata, tags, and other
    contextual information to be provided.

    Args:
        name: The name of the span to create.
        type: The type of the span. Defaults to "general".
        input: A dictionary representing the input data associated with the span.
        output: A dictionary for providing the output associated with the span.
        tags: A list of tags to associate with the span.
        metadata: A dictionary of additional metadata to attach to the span or trace.
        project_name: The name of the project associated with this span.
        model: The model name related to the span or trace.
        provider: The provider responsible for the span or trace.
        flush: Whether to flush the client data after the span is created and processed.
        **kwargs (Dict[str, Any]): Additional parameters that may be passed to the
            context manager.

    Yields:
        An iterator that provides the span data within the context of the span manager lifecycle.
    """
    start_span_parameters = arguments_helpers.StartSpanParameters(
        name=name,
        input=input,
        type=type,
        project_name=project_name,
        model=model,
        provider=provider,
    )
    distributed_headers = arguments_helpers.extract_distributed_trace_headers(kwargs)

    # create span/trace with input parameters
    span_creation_result = base_track_decorator.add_start_candidates(
        start_span_parameters=start_span_parameters,
        opik_distributed_trace_headers=distributed_headers,
        opik_args_data=None,
        tracing_active=True,
        create_duplicate_root_span=True,
        source="sdk",
    )
    # On the span from the start, so updates inside the block merge into them as
    # they do under @track. Not through StartSpanParameters: that would also seed
    # a new trace, which takes the span's final metadata and tags on exit and
    # would then keep any the block replaced.
    span_creation_result.span_data.update(metadata=metadata, tags=tags)

    end_arguments = arguments_helpers.EndSpanParameters(
        input=_span_value_or_argument(span_creation_result.span_data.input, input),
        output=_span_value_or_argument(span_creation_result.span_data.output, output),
        tags=_span_value_or_argument(span_creation_result.span_data.tags, tags),
        metadata=_span_value_or_argument(
            span_creation_result.span_data.metadata, metadata
        ),
        provider=_span_value_or_argument(
            span_creation_result.span_data.provider, provider
        ),
        model=_span_value_or_argument(span_creation_result.span_data.model, model),
    )
    try:
        yield span_creation_result.span_data

        # update end arguments
        end_arguments.input = _span_value_or_argument(
            span_creation_result.span_data.input, input
        )
        end_arguments.output = _span_value_or_argument(
            span_creation_result.span_data.output, output
        )
        end_arguments.tags = _span_value_or_argument(
            span_creation_result.span_data.tags, tags
        )
        end_arguments.metadata = _span_value_or_argument(
            span_creation_result.span_data.metadata, metadata
        )
        end_arguments.provider = _span_value_or_argument(
            span_creation_result.span_data.provider, provider
        )
        end_arguments.model = _span_value_or_argument(
            span_creation_result.span_data.model, model
        )
        end_arguments.attachments = span_creation_result.span_data.attachments
    except Exception as exception:
        LOGGER.error(
            "Error in user's script while executing span context manager: %s",
            str(exception),
            exc_info=True,
        )

        # collect error info
        end_arguments.error_info = error_info_collector.collect(exception)
        end_arguments.output = None
        raise
    finally:
        # save span/trace data at the end of the context manager
        client = opik_client.get_global_client()

        # Don't pass attachments to update() since they're already set on span_data
        # and _update_attachments would duplicate them
        span_kwargs = end_arguments.to_kwargs(ignore_keys=["attachments"])
        # ``{}`` is an explicit clear. ``update`` would turn it into ``None``, and
        # a missing input is omitted from the write. The start message, sent by
        # default, already stored the original input, and a later write that
        # leaves the field out keeps that value. An empty dict is sent and
        # replaces it.
        explicit_empty_input = span_kwargs.get("input") == {}
        if explicit_empty_input:
            del span_kwargs["input"]
        span_data = span_creation_result.span_data.init_end_time()
        span_data.update(**span_kwargs)
        if explicit_empty_input:
            span_data.input = {}
        client.__internal_api__span__(**span_data.as_parameters)

        if span_creation_result.trace_data is not None:
            trace_data = span_creation_result.trace_data.init_end_time()
            trace_kwargs = end_arguments.to_kwargs(
                ignore_keys=["usage", "model", "provider"]
            )
            if explicit_empty_input:
                del trace_kwargs["input"]
            trace_data.update(**trace_kwargs)
            if explicit_empty_input:
                trace_data.input = {}
            client.__internal_api__trace__(**trace_data.as_parameters)

        # Clean up span and trace from context. ``_try_acquire_project_name``
        # (called via ``add_start_candidates`` on enter) may have set the
        # context project name with this span's or trace's id as owner; the
        # matching release calls keep parity with the ``@track`` decorator
        # path in ``base_track_decorator.pop_end_candidates`` /
        # ``pop_end_candidate_trace_data``. Without them the project-name
        # owner leaks across context-manager boundaries.
        opik_context_storage = context_storage.get_current_context_instance()
        opik_context_storage.pop_span_data(ensure_id=span_creation_result.span_data.id)
        opik_context_storage.release_context_project_name_if_owner(
            span_creation_result.span_data.id
        )
        if span_creation_result.trace_data is not None:
            opik_context_storage.pop_trace_data(
                ensure_id=span_creation_result.trace_data.id
            )
            opik_context_storage.release_context_project_name_if_owner(
                span_creation_result.trace_data.id
            )

        if flush:
            client.flush()
