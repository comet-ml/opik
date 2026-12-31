import pytest

import opik
from opik import context_storage, opik_context
from opik.decorator import arguments_helpers, base_track_decorator, tracker
from opik.types import ErrorInfoDict
from tests.testlib import (
    ANY_BUT_NONE,
    ANY_STRING,
    TraceModel,
    assert_equal,
)


def test_start_as_current_trace__inside__happy_flow(fake_backend):
    """Test that the trace parameters are logged correctly when the trace is updated inside the context manager."""
    with opik.start_as_current_trace(
        "test-trace", project_name="test-project", flush=True
    ) as trace:
        trace.tags = ["one", "two", "three"]
        trace.metadata = {"one": "first", "two": "second", "three": "third"}
        trace.input = {"input": "test-input"}
        trace.output = {"output": "test-output"}
        trace.thread_id = "test-thread-123"

    assert len(fake_backend.trace_trees) == 1

    # check the context was cleared after exiting the context manager
    assert opik_context.get_current_trace_data() is None
    assert trace.id not in base_track_decorator.TRACES_CREATED_BY_DECORATOR

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="test-trace",
        project_name="test-project",
        input={"input": "test-input"},
        output={"output": "test-output"},
        tags=["one", "two", "three"],
        metadata={"one": "first", "three": "third", "two": "second"},
        end_time=ANY_BUT_NONE,
        spans=[],
        last_updated_at=ANY_BUT_NONE,
        thread_id="test-thread-123",
        source="sdk",
    )

    assert_equal(expected=EXPECTED_TRACE_TREE, actual=fake_backend.trace_trees[0])


def test_start_as_current_trace__outside__happy_flow(fake_backend):
    """Test that the trace parameters are logged correctly when the trace is updated outside the context manager."""
    with opik.start_as_current_trace(
        "test-trace",
        input={"input": "test-input"},
        output={"output": "test-output"},
        tags=["one", "two", "three"],
        metadata={"one": "first", "two": "second", "three": "third"},
        project_name="test-project",
        thread_id="test-thread-123",
        flush=True,
    ) as trace:
        pass  # No modifications inside the context manager

    assert len(fake_backend.trace_trees) == 1

    # check the context was cleared after exiting the context manager
    assert opik_context.get_current_trace_data() is None
    assert trace.id not in base_track_decorator.TRACES_CREATED_BY_DECORATOR

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="test-trace",
        project_name="test-project",
        input={"input": "test-input"},
        output={"output": "test-output"},
        tags=["one", "two", "three"],
        metadata={"one": "first", "three": "third", "two": "second"},
        thread_id="test-thread-123",
        end_time=ANY_BUT_NONE,
        spans=[],
        last_updated_at=ANY_BUT_NONE,
        source="sdk",
    )

    assert_equal(expected=EXPECTED_TRACE_TREE, actual=fake_backend.trace_trees[0])


def test_start_as_current_trace__mixed__inside_override_outside(fake_backend):
    """Test that the trace tags, metadata, input, output are overridden by the trace.tags and trace.metadata inside the context manager."""
    with opik.start_as_current_trace(
        "test-trace",
        input={"input": "test-input"},
        output={"output": "test-output"},
        tags=["one", "two", "three"],
        metadata={"one": "first", "two": "second", "three": "third"},
        project_name="test-project",
        thread_id="test-thread-123",
        flush=True,
    ) as trace:
        trace.tags = ["four"]
        trace.metadata = {"four": "fourth"}
        trace.input = {"input": "new-test-input"}
        trace.output = {"output": "new-test-output"}
        trace.thread_id = "new-thread-123"

    assert len(fake_backend.trace_trees) == 1

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="test-trace",
        project_name="test-project",
        input={"input": "new-test-input"},
        output={"output": "new-test-output"},
        tags=["four"],
        metadata={
            "four": "fourth",
        },
        thread_id="new-thread-123",
        end_time=ANY_BUT_NONE,
        spans=[],
        last_updated_at=ANY_BUT_NONE,
        source="sdk",
    )

    assert_equal(expected=EXPECTED_TRACE_TREE, actual=fake_backend.trace_trees[0])


def test_start_as_current_trace__user_error__logged_and_raised(fake_backend):
    """Test that the user error is logged and raised properly."""
    with pytest.raises(Exception) as exc_info:
        with opik.start_as_current_trace(
            "test-trace",
            input={"input": "test-input"},
            output={"output": "test-output"},
            tags=["one", "two", "three"],
            metadata={"one": "first", "two": "second", "three": "third"},
            project_name="test-project",
            flush=True,
        ) as trace:
            raise Exception("Test exception")

    assert exc_info.value.args[0] == "Test exception"

    assert len(fake_backend.trace_trees) == 1

    # check the context was cleared after exiting the context manager
    assert opik_context.get_current_trace_data() is None
    assert trace.id not in base_track_decorator.TRACES_CREATED_BY_DECORATOR

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        name="test-trace",
        project_name="test-project",
        input={"input": "test-input"},
        output=None,
        tags=["one", "two", "three"],
        metadata={"one": "first", "three": "third", "two": "second"},
        error_info=ErrorInfoDict(
            exception_type="Exception",
            message="Test exception",
            traceback=ANY_STRING,
        ),
        last_updated_at=ANY_BUT_NONE,
        source="sdk",
    )

    assert_equal(expected=EXPECTED_TRACE_TREE, actual=fake_backend.trace_trees[0])


def test_start_as_current_trace__minimal_parameters__works(fake_backend):
    """Test that the trace context manager works with minimal parameters."""
    with opik.start_as_current_trace("minimal-trace", flush=True):
        pass  # No modifications

    assert len(fake_backend.trace_trees) == 1

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="minimal-trace",
        project_name="Default Project",
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        source="sdk",
    )

    assert_equal(expected=EXPECTED_TRACE_TREE, actual=fake_backend.trace_trees[0])


def test_start_as_current_trace__context_cleanup__trace_removed_after_exit(
    fake_backend,
):
    """Test that the trace is properly removed from context after the context manager exits."""
    # Verify no trace exists before
    assert opik_context.get_current_trace_data() is None

    # Create trace and verify it exists inside context
    with opik.start_as_current_trace("test-trace", flush=True) as trace:
        current_trace = opik_context.get_current_trace_data()
        assert current_trace is not None
        assert current_trace.id == trace.id

    # Verify trace is removed from context after exit
    assert opik_context.get_current_trace_data() is None

    # Verify trace was logged to backend
    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].name == "test-trace"


def test_start_as_current_trace__pop_end_candidates_preserves_trace(fake_backend):
    """
    Regression test: when a stream handler calls pop_end_candidates() inside
    start_as_current_trace, the trace must remain in context so that subsequent
    tracked calls can still attach as children.
    """
    with opik.start_as_current_trace(
        "parent-trace", project_name="test-project", flush=True
    ) as trace_data:
        # Simulate what happens when a decorator creates a span under the trace
        # (e.g., track_anthropic wrapping messages.create)
        base_track_decorator.add_start_candidates(
            start_span_parameters=arguments_helpers.StartSpanParameters(
                name="llm-call",
                type="llm",
                project_name="test-project",
            ),
            opik_distributed_trace_headers=None,
            opik_args_data=None,
            tracing_active=True,
            create_duplicate_root_span=True,
            source="sdk",
        )

        # Simulate what _streams_handler does: pop_end_candidates
        popped_span, popped_trace = base_track_decorator.pop_end_candidates()

        assert popped_span is not None
        # The trace should NOT be popped since it was created by start_as_current_trace
        assert popped_trace is None

        # The trace should still be in context
        current_trace = opik_context.get_current_trace_data()
        assert current_trace is not None
        assert current_trace.id == trace_data.id
        assert current_trace.source == "sdk"

        # A subsequent tracked call should still see the parent trace
        @opik.track(name="child-work", type="tool")
        def do_child_work():
            return "result"

        do_child_work()

    assert opik_context.get_current_trace_data() is None


def test_start_as_current_trace__nested__restores_outer_trace(fake_backend):
    """A nested trace must not clobber the enclosing trace or its project."""
    with opik.start_as_current_trace(
        "outer-trace", project_name="test-project"
    ) as outer_trace:
        with opik.start_as_current_trace("inner-trace") as inner_trace:
            assert opik_context.get_current_trace_data().id == inner_trace.id
            assert opik_context.get_current_span_data() is None

        assert opik_context.get_current_trace_data().id == outer_trace.id
        assert context_storage.get_context_project_name() == "test-project"

    assert opik_context.get_current_trace_data() is None
    assert context_storage.get_context_project_name() is None


def test_start_as_current_trace__nested_inside_track__restores_span_stack(
    fake_backend,
):
    """Tracked calls in an inner trace must not attach to the outer trace's spans."""

    @opik.track(name="parent")
    def parent():
        parent_trace_id = opik_context.get_current_trace_data().id
        parent_span_id = opik_context.get_current_span_data().id

        with opik.start_as_current_trace("inner", flush=True) as inner_trace:
            assert opik_context.get_current_trace_data().id == inner_trace.id
            assert opik_context.get_current_span_data() is None

            @opik.track(name="inner-child")
            def inner_child():
                return "inner-result"

            inner_child()

        assert opik_context.get_current_trace_data().id == parent_trace_id
        assert opik_context.get_current_span_data().id == parent_span_id

        @opik.track(name="outer-child")
        def outer_child():
            return "outer-result"

        outer_child()
        return "parent-result"

    parent()
    tracker.flush_tracker()

    traces = {tree.name: tree for tree in fake_backend.trace_trees}
    assert set(traces) == {"parent", "inner"}

    parent_tree = traces["parent"]
    inner_tree = traces["inner"]
    assert parent_tree.end_time is not None
    assert inner_tree.end_time is not None
    assert [span.name for span in parent_tree.spans] == ["parent"]
    assert [span.name for span in parent_tree.spans[0].spans] == ["outer-child"]
    assert [span.name for span in inner_tree.spans] == ["inner-child"]


def test_start_as_current_trace__nested_error__restores_outer_trace(fake_backend):
    """An exception in a nested trace must still restore the enclosing trace."""
    with opik.start_as_current_trace("outer-trace") as outer_trace:
        with pytest.raises(RuntimeError, match="boom"):
            with opik.start_as_current_trace("inner-trace"):
                raise RuntimeError("boom")

        assert opik_context.get_current_trace_data().id == outer_trace.id

    assert opik_context.get_current_trace_data() is None
