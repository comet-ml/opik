import contextvars
import contextlib
import logging

from typing import List, Optional, Generator, Tuple
from opik.api_objects import span, trace

LOGGER = logging.getLogger(__name__)


class OpikContextStorage:
    """
    Manages span and trace context using Python's contextvars.

    ## IMPORTANT: Working with ContextVars

    This class uses ContextVars to maintain isolated stacks across different
    execution contexts (like threads or async tasks). To ensure proper isolation and safety,
    this implementation uses immutable tuples for stack storage.

    ### DO use immutable data structures and create-new-set pattern:

    For adding elements:
    ```python
    # Get current tuple and create a new one with added element
    stack = spans_stack_context.get()
    spans_stack_context.set(stack + (new_element,))
    ```

    For removing elements:
    ```python
    # Get current tuple and create a new one without the last element
    stack = spans_stack_context.get()
    spans_stack_context.set(stack[:-1])
    ```

    The methods in this class follow these patterns and provide a safe API
    for manipulating the context stacks.

    ## Finished data is never current data

    That isolation cuts both ways: a push made in one task and a pop made in another
    do not meet, because the second task only ever saw a copy. A callback-based
    integration can end up on exactly that split - LangChain runs a handler's start
    callbacks in the caller's task but its end/error callbacks inside
    `asyncio.create_task(..., context=copy_context())`
    (`langchain_core.callbacks.manager.shielded`), so the pop cannot reach the push.

    So the getters do not trust a stale write: trace and span data carrying an
    `end_time` has been finalized and sent, and is reported as absent rather than as
    the current observation. Otherwise later work would be parented under a closed
    span inside a closed trace and silently mis-attributed. `pop_span_data` discards
    finished spans the same way before it pops, which puts a contract on its callers
    (see its docstring). `pop_trace_data` and `clear_*` act on what is actually stored.
    """

    def __init__(self) -> None:
        self._current_trace_data_context: contextvars.ContextVar[
            Optional[trace.TraceData]
        ] = contextvars.ContextVar("current_trace_data", default=None)
        default_span_stack: Tuple[span.SpanData, ...] = tuple()
        self._spans_data_stack_context: contextvars.ContextVar[
            Tuple[span.SpanData, ...]
        ] = contextvars.ContextVar("spans_data_stack", default=default_span_stack)
        self._current_project_name_context: contextvars.ContextVar[Optional[str]] = (
            contextvars.ContextVar("current_project_name", default=None)
        )
        self._current_project_name_owner_context: contextvars.ContextVar[
            Optional[str]
        ] = contextvars.ContextVar("current_project_name_owner", default=None)

    def _has_span_id(self, span_id: str) -> bool:
        return any(span.id == span_id for span in self._spans_data_stack_context.get())

    def _raw_top_span_data(self) -> Optional[span.SpanData]:
        stack = self._spans_data_stack_context.get()
        return stack[-1] if stack else None

    def _discard_finished_spans(self) -> None:
        """Drop already-finished spans from the top of the span stack.

        A span gets an ``end_time`` only when it is finalized and sent, so a finished
        span still sitting on this stack is one whose pop never reached this context.
        That happens when a callback-based integration pushes a span in one asyncio
        task and pops it in another: an asyncio task gets a *copy* of the context it
        was created in, so the pop lands in the copy and the push stays here. Reporting
        such a span as the current one would parent later work under a span that is
        already closed, inside a trace that is already closed - the same silent
        mis-attribution the pops exist to prevent. So it is discarded on read.
        """
        stack = self._spans_data_stack_context.get()
        finished_on_top = 0
        for span_data in reversed(stack):
            if span_data.end_time is None:
                break
            finished_on_top += 1

        if finished_on_top > 0:
            self._spans_data_stack_context.set(stack[: len(stack) - finished_on_top])

    def trim_span_data_stack_to_certain_span(self, span_id: str) -> None:
        """
        If span with the given id exists in the stack, eliminates the spans from the stack
        until the span with the given id is at the top.

        Intended to be used in the modules that perform unsafe manipulations with the
        span data stack (when there is a risk of missing the pop operation, e.g. in callback-based integrations).

        When the id of the span that SHOULD be on top is known, we can trim
        the stack to remove hanged spans if there are any.

        Args:
            span_id: The id of the span to trim the stack to.
        Returns:
            None
        """
        if not self._has_span_id(span_id):
            return

        stack = self._spans_data_stack_context.get()
        new_stack_list: List[span.SpanData] = []
        for span_data in stack:
            new_stack_list.append(span_data)
            if span_data.id == span_id:
                break

        self._spans_data_stack_context.set(tuple(new_stack_list))

    def top_span_data(self) -> Optional[span.SpanData]:
        self._discard_finished_spans()
        return self._raw_top_span_data()

    def pop_span_data(
        self,
        ensure_id: Optional[str] = None,
    ) -> Optional[span.SpanData]:
        """
        Pops the span from the stack.

        Finished spans on top of the stack are discarded first, as in `top_span_data`:
        their own pop landed in another task's copy of this context, and handing one
        to the caller would finalize it twice. So a caller must pop its span before it
        finalizes it (sets `end_time`). A span finalized first is discarded as stale,
        and an unqualified pop then removes the live span beneath it, which is the
        caller's parent. `@track`, `temporary_context` and the legacy ADK tracer all
        pop first. A caller that cannot must pass `ensure_id`, which then returns None
        and leaves the parent in place.

        Args:
            ensure_id: If provided, it will pop the span only if it has the given id.
                Intended to be used in the modules that perform unsafe manipulations with the
                span data stack (when there is a risk of missing the add or pop operation,
                e.g. in callback-based integrations), to make sure the correct span is popped.
        Returns:
            The span that was popped from the stack or None.
        """
        self._discard_finished_spans()

        current_span_data = self._raw_top_span_data()
        if current_span_data is None:
            return None

        if ensure_id is None:
            stack = self._spans_data_stack_context.get()
            self._spans_data_stack_context.set(stack[:-1])
            return current_span_data

        if current_span_data.id == ensure_id:
            return self.pop_span_data()

        STACK_IS_EMPTY_OR_THE_ID_DOES_NOT_MATCH = None
        return STACK_IS_EMPTY_OR_THE_ID_DOES_NOT_MATCH

    def add_span_data(self, span: span.SpanData) -> None:
        stack = self._spans_data_stack_context.get()
        self._spans_data_stack_context.set(stack + (span,))

    def span_data_stack_empty(self) -> bool:
        self._discard_finished_spans()
        return len(self._spans_data_stack_context.get()) == 0

    def span_data_stack_size(self) -> int:
        self._discard_finished_spans()
        return len(self._spans_data_stack_context.get())

    def get_trace_data(self) -> Optional[trace.TraceData]:
        trace_data = self._current_trace_data_context.get()

        if trace_data is not None and trace_data.end_time is not None:
            # A finished trace left in the context is the trace counterpart of the
            # finished spans dropped by `_discard_finished_spans` - its pop landed in
            # another task's copy of this context. Attaching to it would add spans to
            # a trace that has already been sent as complete.
            self._current_trace_data_context.set(None)
            return None

        return trace_data

    def pop_trace_data(
        self, ensure_id: Optional[str] = None
    ) -> Optional[trace.TraceData]:
        """
        Pops the trace from the context.
        Args:
            ensure_id: If provided, it will pop the trace only if it has the given id.
                Intended to be used in the modules that perform unsafe manipulations with the
                trace data (when there is a risk of missing the set operation,
                e.g. in callback-based integrations), to make sure the correct trace is popped.
        Returns:
            The trace that was popped from the context or None.
        """
        trace_data = self._current_trace_data_context.get()

        if trace_data is None:
            return None

        if ensure_id is not None and trace_data.id != ensure_id:
            return None

        self.set_trace_data(None)
        return trace_data

    def set_trace_data(self, trace: Optional[trace.TraceData]) -> None:
        self._current_trace_data_context.set(trace)

    def get_context_project_name(self) -> Optional[str]:
        return self._current_project_name_context.get()

    def try_acquire_context_project_name(
        self, project_name: str, owner_id: str
    ) -> bool:
        """Try to set the project name for the current context.

        The first caller becomes the owner. Subsequent calls with a
        different ``owner_id`` are ignored (with a warning if the
        requested project name differs).

        Returns ``True`` if this call became the owner, ``False`` otherwise.
        """
        current_owner = self._current_project_name_owner_context.get()
        if current_owner is not None:
            current_project = self._current_project_name_context.get()
            if current_project != project_name:
                LOGGER.warning(
                    "Attempted to set project name to %r, but it is already "
                    "set to %r by the enclosing trace/span. The outer "
                    "project name will be used.",
                    project_name,
                    current_project,
                )
            return False

        self._current_project_name_context.set(project_name)
        self._current_project_name_owner_context.set(owner_id)
        return True

    def release_context_project_name_if_owner(self, owner_id: str) -> None:
        """Release project name ownership if ``owner_id`` matches."""
        if self._current_project_name_owner_context.get() == owner_id:
            self._current_project_name_context.set(None)
            self._current_project_name_owner_context.set(None)

    def _raw_set_context_project_name(
        self, project_name: Optional[str]
    ) -> contextvars.Token:
        """Low-level set used by ``temporary_context`` for save/restore."""
        return self._current_project_name_context.set(project_name)

    def _raw_reset_context_project_name(self, token: contextvars.Token) -> None:
        """Low-level reset used by ``temporary_context`` for save/restore."""
        self._current_project_name_context.reset(token)

    def clear_spans(self) -> None:
        self._spans_data_stack_context.set(tuple())

    def clear_all(self) -> None:
        self._current_trace_data_context.set(None)
        self._current_project_name_context.set(None)
        self._current_project_name_owner_context.set(None)
        self.clear_spans()


_context_storage = OpikContextStorage()

top_span_data = _context_storage.top_span_data
pop_span_data = _context_storage.pop_span_data
add_span_data = _context_storage.add_span_data
span_data_stack_empty = _context_storage.span_data_stack_empty
get_trace_data = _context_storage.get_trace_data
pop_trace_data = _context_storage.pop_trace_data
set_trace_data = _context_storage.set_trace_data
get_context_project_name = _context_storage.get_context_project_name
try_acquire_context_project_name = _context_storage.try_acquire_context_project_name
release_context_project_name_if_owner = (
    _context_storage.release_context_project_name_if_owner
)
clear_all = _context_storage.clear_all
span_data_stack_size = _context_storage.span_data_stack_size
trim_span_data_stack_to_certain_span = (
    _context_storage.trim_span_data_stack_to_certain_span
)


def resolve_project_name(
    default: Optional[str],
    caller: str,
) -> Optional[str]:
    """Resolve project name for an integration or callback.

    If an active project context exists (set by ``@track`` or
    ``opik.project_context``), it takes precedence over *default*.
    A warning is logged when *default* is overridden.
    """
    context_project = get_context_project_name()
    if context_project is not None:
        if default is not None and default != context_project:
            LOGGER.warning(
                '%s was initialized with project "%s", but the active '
                'context uses "%s". The context project will be used.',
                caller,
                default,
                context_project,
            )
        return context_project
    return default


def get_current_context_instance() -> OpikContextStorage:
    return _context_storage


@contextlib.contextmanager
def project_context(project_name: str) -> Generator[None, None, None]:
    """
    Context manager that sets the project name for all Opik operations
    (traces, spans, agent configs, etc.) within the block.

    The first context to set a project name becomes the owner. Nested
    ``project_context`` or ``@track(project_name=...)`` calls with a
    different name are ignored (a warning is logged) and the outer
    project name is preserved.

    Usage::

        with project_context("customer-support"):
            customer_support_agent(query)
    """
    owner_id = f"project_context_{id(project_name)}_{id(object())}"
    acquired = try_acquire_context_project_name(project_name, owner_id)
    try:
        yield
    finally:
        if acquired:
            release_context_project_name_if_owner(owner_id)


@contextlib.contextmanager
def temporary_trace_only_context(
    trace_data: Optional[trace.TraceData],
) -> Generator[None, None, None]:
    """
    Temporarily makes `trace_data` the current trace and hides the current span stack.

    The trace-only counterpart of `temporary_context`, for work that belongs to a
    trace with no span of its own (for example a top-level call tracked with
    `create_duplicate_root_span=False`). Spans created inside the block attach to
    that trace directly, and `get_current_span_data` sees no span. The caller's span
    stack, trace and project name are restored on exit. If `trace_data` is None, the current
    trace is kept.
    """
    original_trace = get_trace_data()
    original_spans = _context_storage._spans_data_stack_context.get()
    # The caller's project name may have no owner (e.g. set by `temporary_context`
    # while a generator body runs), so releasing by owner would clear it. Snapshot
    # both the project name and its owner and restore them as they were.
    original_project_name = _context_storage._current_project_name_context.get()
    original_project_name_owner = (
        _context_storage._current_project_name_owner_context.get()
    )
    try:
        _context_storage._spans_data_stack_context.set(())
        if trace_data is not None:
            set_trace_data(trace_data)
            if trace_data.project_name is not None:
                try_acquire_context_project_name(trace_data.project_name, trace_data.id)
        yield
    finally:
        _context_storage._spans_data_stack_context.set(original_spans)
        set_trace_data(original_trace)
        _context_storage._current_project_name_context.set(original_project_name)
        _context_storage._current_project_name_owner_context.set(
            original_project_name_owner
        )


@contextlib.contextmanager
def resumed_span_stack(
    suspended_spans: List[span.SpanData],
) -> Generator[None, None, None]:
    """Make the spans a generator left open at its last `yield` current again.

    Spans still open when the block exits are kept in `suspended_spans` for the
    next resume and removed from the stack, so the caller never sees them.
    """
    caller_stack = _context_storage._spans_data_stack_context.get()
    _context_storage._spans_data_stack_context.set(
        caller_stack + tuple(suspended_spans)
    )
    try:
        yield
    finally:
        stack = _context_storage._spans_data_stack_context.get()
        suspended_spans[:] = stack[len(caller_stack) :]
        _context_storage._spans_data_stack_context.set(caller_stack)


@contextlib.contextmanager
def temporary_context(
    span_data: span.SpanData, trace_data: Optional[trace.TraceData]
) -> Generator[None, None, None]:
    """
    Temporarily adds span and trace data to the context.
    If trace_data is None, it has no effect on the current trace in the context.
    """
    try:
        original_trace = get_trace_data()

        if trace_data is not None:
            set_trace_data(trace=trace_data)

        project_token = None
        if span_data.project_name is not None:
            project_token = _context_storage._raw_set_context_project_name(
                span_data.project_name
            )

        add_span_data(span_data)

        yield
    finally:
        set_trace_data(original_trace)
        if project_token is not None:
            _context_storage._raw_reset_context_project_name(project_token)
        pop_span_data()
