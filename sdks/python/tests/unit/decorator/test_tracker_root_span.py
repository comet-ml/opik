import asyncio
import gc
import inspect
import logging
import threading
from typing import Any, AsyncGenerator, Callable, Generator, List, Optional
from unittest import mock

import pytest

from opik import context_storage, opik_context
from opik.api_objects import opik_client, trace
from opik.decorator import base_track_decorator, tracker
from .generator_test_helpers import (
    _assert_ended_without_output,
    _collect_async,
    _drop_async_generator,
    _expected_generator_trace,
    _passthrough,
)
from ...testlib import (
    ANY_BUT_NONE,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)


def test_track__disable_root_span__no_root_span_created__happy_flow(
    fake_backend, capture_log_check_errors
):
    """Test that the root span is not created when create_root_span=False."""

    @tracker.track
    def f_inner(x):
        return "inner-output"

    @tracker.track(create_duplicate_root_span=False)
    def f_outer(x):
        f_inner("inner-input")
        return "outer-output"

    f_outer("outer-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={"x": "outer-input"},
        output={"output": "inner-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_inner",
                input={"x": "inner-input"},
                output={"output": "inner-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__disable_root_span__at_nested_span__all_spans_created(
    fake_backend, capture_log_check_errors
):
    """Test that the nested span is created even if marked with create_duplicate_root_span=False."""

    @tracker.track(create_duplicate_root_span=False)
    def f_inner(x):
        return "inner-output"

    @tracker.track
    def f_outer(x):
        f_inner("inner-input")
        return "outer-output"

    f_outer("outer-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={"x": "outer-input"},
        output={"output": "outer-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={"x": "outer-input"},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={"x": "inner-input"},
                        output={"output": "inner-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__disable_root_span__distributed_tracing_with_headers__root_span_created(
    fake_backend, capture_log_check_errors
):
    """Test that the root span is created when distributed tracing is enabled even if create_duplicate_root_span=False."""

    @tracker.track(create_duplicate_root_span=False)
    def f_remote(y, thread_id):
        return f"f-remote-output-from-{thread_id}"

    def distributed_node_runner(y, thread_id, opik_headers):
        f_remote(y, thread_id, opik_distributed_trace_headers=opik_headers)
        return "result-from-node-runner"

    @tracker.track
    def f_outer(x):
        distributed_trace_headers = opik_context.get_distributed_trace_headers()

        t1 = threading.Thread(
            target=distributed_node_runner,
            args=("remote-input-1", "thread-1", distributed_trace_headers),
        )
        t1.start()
        t1.join()
        return "outer-output"

    f_outer("outer-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={"x": "outer-input"},
        output={"output": "outer-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={"x": "outer-input"},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_remote",
                        input={"y": "remote-input-1", "thread_id": "thread-1"},
                        output={"output": "f-remote-output-from-thread-1"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__disable_root_span__trace_already_created_by_hand__root_span_created(
    fake_backend, capture_log_check_errors
):
    """Test that the root span is created anyway when create_duplicate_root_span=False when trace was created manually."""

    @tracker.track
    def nested_function(x):
        return "nested-output"

    @tracker.track(create_duplicate_root_span=False)
    def top_function(x):
        nested_function(x)
        return "top-output"

    client = opik_client.get_global_client()
    trace_data = trace.TraceData(
        id="manually-created-trace-id",
        name="manually-created-trace",
        input={"input": "input-of-manually-created-trace"},
    )
    context_storage.set_trace_data(trace_data)

    top_function("top-input")

    context_storage.pop_trace_data()

    # Send a create-trace message manually
    client.trace(
        id="manually-created-trace-id",
        name="manually-created-trace",
        input={"input": "input-of-manually-created-trace"},
        output={"output": "output-of-manually-created-trace"},
    )

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="manually-created-trace",
        input={"input": "input-of-manually-created-trace"},
        output={"output": "output-of-manually-created-trace"},
        start_time=mock.ANY,  # not ANY_BUT_NONE because we created span manually in the test
        end_time=mock.ANY,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="top_function",
                input={"x": "top-input"},
                output={"output": "top-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="nested_function",
                        input={"x": "top-input"},
                        output={"output": "nested-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_track__disable_root_span__async_function__no_root_span_created__happy_flow(
    fake_backend, capture_log_check_errors
):
    """Test that the root span is not created when create_duplicate_root_span=False in an async function."""

    @tracker.track
    async def async_f_inner(y):
        await asyncio.sleep(0.01)
        return "inner-output"

    @tracker.track(create_duplicate_root_span=False)
    async def async_f_outer(x):
        await async_f_inner("inner-input")
        return "outer-output"

    await async_f_outer("outer-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_f_outer",
        input={"x": "outer-input"},
        output={"output": "inner-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_f_inner",
                input={"y": "inner-input"},
                output={"output": "inner-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_track__disable_root_span__async_generator_consumer__no_root_span_created(
    fake_backend, capture_log_check_errors
):
    """Test that the root span is not created when an async def consumer of an async generator is tracked with create_duplicate_root_span=False."""

    @tracker.track
    async def some_async_work():
        await asyncio.sleep(0.001)

    @tracker.track
    async def async_generator(y):
        await some_async_work()

        for item in ["yielded-1", " yielded-2", " yielded-3"]:
            yield item

    @tracker.track(create_duplicate_root_span=False)
    async def async_generator_user(x):
        async for _ in async_generator("generator-input"):
            pass

        return "generator-user-output"

    await async_generator_user("generator-user-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_generator_user",
        input={"x": "generator-user-input"},
        output={"output": "generator-user-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_generator",
                input={"y": "generator-input"},
                output={"output": "yielded-1 yielded-2 yielded-3"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="some_async_work",
                        input={},
                        output=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize("span_type", ["llm", "tool"])
def test_track__disable_root_span__no_root_span_created__show_warning_for_type(
    span_type, fake_backend, capture_log_check_errors
):
    """Test that the root span is not created when create_root_span=False."""

    @tracker.track
    def f_inner(x):
        return "inner-output"

    @tracker.track(create_duplicate_root_span=False, type=span_type)
    def f_outer(x):
        f_inner("inner-input")
        return "outer-output"

    f_outer("outer-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={"x": "outer-input"},
        output={"output": "inner-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_inner",
                input={"x": "inner-input"},
                output={"output": "inner-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])

    # check that the warning is logged
    message = "The root span 'f_outer' of type '%s' will not be created because its creation was explicitly disabled along with the root trace."
    assert message % span_type in capture_log_check_errors.text


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__generator_exhausted__trace_ended_after_iteration(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            yield value

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            await asyncio.sleep(0)
            yield value

    async def consume() -> List[str]:
        generator = af("generator-input")
        first = await generator.__anext__()
        # The trace must stay open while the generator is being iterated.
        tracker.flush_tracker()
        assert all(t.end_time is None for t in fake_backend.trace_trees)
        return [first] + [value async for value in generator]

    if is_async:
        assert asyncio.run(consume()) == ["yielded-1", " yielded-2", " yielded-3"]
    else:
        generator = f("generator-input")
        assert next(generator) == "yielded-1"
        tracker.flush_tracker()
        assert all(t.end_time is None for t in fake_backend.trace_trees)
        assert list(generator) == [" yielded-2", " yielded-3"]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            "yielded-1 yielded-2 yielded-3",
            name="af" if is_async else "f",
            root_span=False,
        ),
        fake_backend.trace_trees[0],
    )
    assert context_storage.get_trace_data() is None


def test_track__wrapped_generator_without_duplicate_root_span__tracked_function_inside__attached_to_trace(
    fake_backend: Any,
) -> None:
    # Without the duplicate root span, spans created while iterating belong to the
    # trace directly, as they do while a regular call with this option runs.
    @tracker.track
    def f_inner() -> str:
        current_span = opik_context.get_current_span_data()
        assert current_span is not None
        assert current_span.name == "f_inner"
        return "inner-output"

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        f_inner()
        yield "yielded-1"
        f_inner()
        yield " yielded-2"

    assert list(f("generator-input")) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    inner_span = SpanModel(
        id=ANY_BUT_NONE,
        name="f_inner",
        input={},
        output={"output": "inner-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=[],
        source="sdk",
    )
    expected = _expected_generator_trace(
        "yielded-1 yielded-2", name="f", root_span=False
    )
    expected.spans = [inner_span, inner_span]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__capture_output_disabled__output_not_logged(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False, capture_output=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"
        yield " yielded-2"

    @tracker.track(create_duplicate_root_span=False, capture_output=False)
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"
        yield " yielded-2"

    if is_async:
        assert asyncio.run(_collect_async(af("generator-input"))) == [
            "yielded-1",
            " yielded-2",
        ]
    else:
        assert list(f("generator-input")) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            None, name="af" if is_async else "f", root_span=False
        ),
        fake_backend.trace_trees[0],
    )


@pytest.mark.parametrize("close", [False, True], ids=["dropped", "closed"])
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__never_iterated__trace_ended_without_output(
    fake_backend: Any,
    is_async: bool,
    close: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"

    if is_async:
        if close:

            async def close_generator() -> None:
                generator = af("generator-input")
                await generator.aclose()

            asyncio.run(close_generator())
        else:
            asyncio.run(_drop_async_generator(af("generator-input")))
    else:
        generator = f("generator-input")
        if close:
            generator.close()
        del generator
        gc.collect()

    tracker.flush_tracker()

    _assert_ended_without_output(fake_backend, root_span=False)


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__consumer_stops_early__trace_ended_with_what_was_yielded(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            yield value

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            yield value

    async def stop_early() -> None:
        generator = af("generator-input")
        async for _ in generator:
            break
        await _drop_async_generator(generator)

    if is_async:
        asyncio.run(stop_early())
    else:
        generator = f("generator-input")
        for _ in generator:
            break
        del generator
        gc.collect()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            "yielded-1", name="af" if is_async else "f", root_span=False
        ),
        fake_backend.trace_trees[0],
    )


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__error_raised_while_iterating__trace_ended_with_error_info(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"
        raise ValueError("boom")

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"
        raise ValueError("boom")

    async def consume() -> None:
        async for _ in af("generator-input"):
            pass

    with pytest.raises(ValueError, match="boom"):
        if is_async:
            asyncio.run(consume())
        else:
            list(f("generator-input"))

    tracker.flush_tracker()

    expected = _expected_generator_trace(
        None, name="af" if is_async else "f", root_span=False
    )
    expected.error_info = {
        "exception_type": "ValueError",
        "message": "boom",
        "traceback": ANY_STRING,
    }
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator_without_duplicate_root_span__consumed_in_another_tracked_function__spans_in_body_attached_to_generator_trace(
    fake_backend: Any,
    is_async: bool,
) -> None:
    # The generator owns only its trace, so while its body runs the consumer's span
    # must be hidden: spans created in the body belong to the generator's trace.
    seen_spans: List[Any] = []

    @tracker.track
    def child() -> str:
        seen_spans.append(opik_context.get_current_span_data())
        return "c"

    @tracker.track
    async def achild() -> str:
        seen_spans.append(opik_context.get_current_span_data())
        return "c"

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def gen(x: str) -> Generator[str, None, None]:
        child()
        assert opik_context.get_current_span_data() is None
        yield "a"

    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    async def agen(x: str) -> AsyncGenerator[str, None]:
        await achild()
        assert opik_context.get_current_span_data() is None
        yield "a"

    @tracker.track
    def consumer(g: Generator[str, None, None]) -> List[str]:
        return list(g)

    @tracker.track
    async def aconsumer(g: AsyncGenerator[str, None]) -> List[str]:
        return [value async for value in g]

    if is_async:
        assert asyncio.run(aconsumer(agen("in"))) == ["a"]
    else:
        assert consumer(gen("in")) == ["a"]
    tracker.flush_tracker()

    child_span = SpanModel(
        id=ANY_BUT_NONE,
        name="achild" if is_async else "child",
        input={},
        output={"output": "c"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=[],
        source="sdk",
    )
    expected_generator_trace = TraceModel(
        id=ANY_BUT_NONE,
        name="agen" if is_async else "gen",
        input={"x": "in"},
        output={"output": "a"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[child_span],
        source="sdk",
    )
    expected_consumer_trace = TraceModel(
        id=ANY_BUT_NONE,
        name="aconsumer" if is_async else "consumer",
        input={"g": ANY_BUT_NONE},
        output={"output": ["a"]},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="aconsumer" if is_async else "consumer",
                input={"g": ANY_BUT_NONE},
                output={"output": ["a"]},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(seen_spans) == 1
    assert seen_spans[0] is not None and seen_spans[0].name == child_span.name
    assert len(fake_backend.trace_trees) == 2
    trees = {tree.name: tree for tree in fake_backend.trace_trees}
    assert_equal(expected_generator_trace, trees[expected_generator_trace.name])
    assert_equal(expected_consumer_trace, trees[expected_consumer_trace.name])
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


def test_track__wrapped_generator_without_duplicate_root_span__tracking_handover_fails__raw_generator_returned_and_context_clean(
    fake_backend: Any,
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"

    monkeypatch.setattr(
        base_track_decorator,
        "pop_end_candidate_trace_data",
        mock.Mock(side_effect=RuntimeError("tracking failed")),
    )

    with caplog.at_level(logging.ERROR, logger="opik"):
        generator = f("generator-input")

    assert inspect.isgenerator(generator)
    assert list(generator) == ["yielded-1"]
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None
    assert "tracking failed" in caplog.text


_PROJECT_NAME_INPUTS = {"x": "in"}


def _expected_generator_project_trace(
    name: str,
    project_name: str,
    output: str,
    root_span: bool,
    input: Optional[dict] = None,
) -> TraceModel:
    logged_output = {"output": output}
    logged_input = _PROJECT_NAME_INPUTS if input is None else input
    spans = []
    if root_span:
        spans.append(
            SpanModel(
                id=ANY_BUT_NONE,
                name=name,
                input=logged_input,
                output=logged_output,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
                project_name=project_name,
            )
        )
    return TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input=logged_input,
        output=logged_output,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=spans,
        source="sdk",
        project_name=project_name,
    )


async def _consume_async(
    outer: Callable[[Any], AsyncGenerator[str, None]], generator: Any
) -> None:
    async for _ in outer(generator):
        pass


# A generator created at the top level with create_duplicate_root_span=False owns only
# its trace. Consuming it runs its body in `temporary_trace_only_context`, which must
# give the enclosing generator back its project name: that name has no owner there,
# so releasing the inner trace's project by owner would clear it.
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__trace_only_returned_generator_consumed_in_tracked_generator__outer_project_name_preserved(
    fake_backend: Any,
    is_async: bool,
) -> None:
    seen_projects: List[Optional[str]] = []

    @tracker.track(project_name="inner-proj", create_duplicate_root_span=False)
    @_passthrough
    def inner(x: str) -> Generator[str, None, None]:
        seen_projects.append(context_storage.get_context_project_name())
        yield "a"

    @tracker.track(project_name="inner-proj", create_duplicate_root_span=False)
    @_passthrough
    async def ainner(x: str) -> AsyncGenerator[str, None]:
        seen_projects.append(context_storage.get_context_project_name())
        yield "a"

    @tracker.track(project_name="outer-proj")
    def outer(g: Generator[str, None, None]) -> Generator[str, None, None]:
        seen_projects.append(context_storage.get_context_project_name())
        for _ in g:
            pass
        seen_projects.append(context_storage.get_context_project_name())
        yield "b"
        # Resumed after the inner generator finished: still the outer project.
        seen_projects.append(context_storage.get_context_project_name())

    @tracker.track(project_name="outer-proj")
    async def aouter(g: Any) -> AsyncGenerator[str, None]:
        seen_projects.append(context_storage.get_context_project_name())
        async for _ in g:
            pass
        seen_projects.append(context_storage.get_context_project_name())
        yield "b"
        seen_projects.append(context_storage.get_context_project_name())

    if is_async:
        asyncio.run(_consume_async(aouter, ainner("in")))
    else:
        assert list(outer(inner("in"))) == ["b"]

    tracker.flush_tracker()

    assert seen_projects == [
        "outer-proj",  # outer generator body, before consuming the inner generator
        "inner-proj",  # inner trace-only generator body
        "outer-proj",  # outer generator body, after consuming it
        "outer-proj",  # outer generator body, resumed after a yield
    ]
    assert context_storage.get_context_project_name() is None
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None

    assert len(fake_backend.trace_trees) == 2
    trees = {tree.name: tree for tree in fake_backend.trace_trees}
    assert_equal(
        _expected_generator_project_trace(
            "ainner" if is_async else "inner",
            "inner-proj",
            "a",
            root_span=False,
        ),
        trees["ainner" if is_async else "inner"],
    )
    assert_equal(
        _expected_generator_project_trace(
            "aouter" if is_async else "outer",
            "outer-proj",
            "b",
            root_span=True,
            input={"g": ANY_BUT_NONE},
        ),
        trees["aouter" if is_async else "outer"],
    )


def _direct_generator_pair(is_async: bool, **track_kwargs: Any) -> Callable[..., Any]:
    @tracker.track(**track_kwargs)
    def gen(x: str) -> Generator[str, None, None]:
        yield "yielded-1"
        yield " yielded-2"

    @tracker.track(**track_kwargs)
    async def agen(x: str) -> AsyncGenerator[str, None]:
        await asyncio.sleep(0)
        yield "yielded-1"
        yield " yielded-2"

    return agen if is_async else gen


def _consume_direct(generator: Any, is_async: bool) -> List[str]:
    if is_async:
        return asyncio.run(_collect_async(generator))
    return list(generator)


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__generator_exhausted__trace_has_no_spans(
    fake_backend: Any,
    is_async: bool,
) -> None:
    generator = _direct_generator_pair(is_async, create_duplicate_root_span=False)(
        "generator-input"
    )
    assert _consume_direct(generator, is_async) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            "yielded-1 yielded-2",
            name="agen" if is_async else "gen",
            root_span=False,
        ),
        fake_backend.trace_trees[0],
    )
    assert fake_backend.trace_trees[0].end_time is not None
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__tracked_function_inside__attached_to_trace(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track
    def f_inner() -> str:
        return "inner-output"

    @tracker.track(create_duplicate_root_span=False)
    def gen(x: str) -> Generator[str, None, None]:
        f_inner()
        yield "yielded-1"
        f_inner()
        yield " yielded-2"

    @tracker.track(create_duplicate_root_span=False)
    async def agen(x: str) -> AsyncGenerator[str, None]:
        f_inner()
        yield "yielded-1"
        f_inner()
        yield " yielded-2"

    generator = (agen if is_async else gen)("generator-input")
    assert _consume_direct(generator, is_async) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    inner_span = SpanModel(
        id=ANY_BUT_NONE,
        name="f_inner",
        input={},
        output={"output": "inner-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=[],
        source="sdk",
    )
    expected = _expected_generator_trace(
        "yielded-1 yielded-2",
        name="agen" if is_async else "gen",
        root_span=False,
    )
    # Nested calls attach directly to the trace, so they are top-level spans
    # (parent_span_id=None) and the suppressed generator span is absent.
    expected.spans = [inner_span, inner_span]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__error_raised_while_iterating__trace_ended_once(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    def gen(x: str) -> Generator[str, None, None]:
        yield "yielded-1"
        raise ValueError("boom")

    @tracker.track(create_duplicate_root_span=False)
    async def agen(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"
        raise ValueError("boom")

    with pytest.raises(ValueError, match="boom"):
        _consume_direct((agen if is_async else gen)("generator-input"), is_async)

    tracker.flush_tracker()

    expected = _expected_generator_trace(
        None, name="agen" if is_async else "gen", root_span=False
    )
    expected.error_info = {
        "exception_type": "ValueError",
        "message": "boom",
        "traceback": ANY_STRING,
    }
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


@pytest.mark.parametrize("close", [False, True], ids=["dropped", "closed"])
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__closed_before_exhausted__trace_ended_once(
    fake_backend: Any,
    is_async: bool,
    close: bool,
) -> None:
    if is_async:

        async def stop_early() -> None:
            generator = _direct_generator_pair(True, create_duplicate_root_span=False)(
                "generator-input"
            )
            assert await generator.__anext__() == "yielded-1"
            if close:
                await generator.aclose()
                return
            del generator
            gc.collect()
            for _ in range(10):
                await asyncio.sleep(0)

        asyncio.run(stop_early())
    else:
        generator = _direct_generator_pair(False, create_duplicate_root_span=False)(
            "generator-input"
        )
        assert next(generator) == "yielded-1"
        if close:
            generator.close()
        del generator
        gc.collect()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            "yielded-1", name="agen" if is_async else "gen", root_span=False
        ),
        fake_backend.trace_trees[0],
    )
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


@pytest.mark.asyncio
async def test_track__async_generator_without_duplicate_root_span__cancelled__trace_ended_once(
    fake_backend: Any,
) -> None:
    ready_to_cancel = asyncio.Event()
    release = asyncio.Event()

    @tracker.track(create_duplicate_root_span=False)
    async def agen(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"
        ready_to_cancel.set()
        await release.wait()
        yield " yielded-2"

    generator = agen("generator-input")

    async def consume() -> None:
        assert await generator.__anext__() == "yielded-1"
        await generator.__anext__()

    task = asyncio.create_task(consume())
    await ready_to_cancel.wait()
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task

    tracker.flush_tracker()
    expected = _expected_generator_trace("", name="agen", root_span=False)
    expected.output = None
    expected.error_info = {
        "exception_type": "CancelledError",
        "message": None,
        "traceback": ANY_STRING,
    }
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])

    await generator.aclose()
    tracker.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_with_source__trace_root_span_and_nested_child_carry_source(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track
    def f_inner() -> str:
        return "inner-output"

    @tracker.track(source="experiment")
    def gen(x: str) -> Generator[str, None, None]:
        f_inner()
        yield "yielded-1"

    @tracker.track(source="experiment")
    async def agen(x: str) -> AsyncGenerator[str, None]:
        f_inner()
        yield "yielded-1"

    generator = (agen if is_async else gen)("generator-input")
    assert _consume_direct(generator, is_async) == ["yielded-1"]
    tracker.flush_tracker()

    name = "agen" if is_async else "gen"
    expected = TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input={"x": "generator-input"},
        output={"output": "yielded-1"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name=name,
                input={"x": "generator-input"},
                output={"output": "yielded-1"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={},
                        output={"output": "inner-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="experiment",
                    )
                ],
                source="experiment",
            )
        ],
        source="experiment",
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("span_type", ["llm", "tool"])
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__show_warning_for_type(
    span_type: str,
    is_async: bool,
    fake_backend: Any,
    capture_log_check_errors: Any,
) -> None:
    generator = _direct_generator_pair(
        is_async, create_duplicate_root_span=False, type=span_type
    )("generator-input")
    assert _consume_direct(generator, is_async) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].spans == []
    name = "agen" if is_async else "gen"
    message = (
        "The root span '%s' of type '%s' will not be created because "
        "its creation was explicitly disabled along with the root trace."
    )
    assert message % (name, span_type) in capture_log_check_errors.text


def test_track__generator_without_duplicate_root_span__distributed_tracing_with_headers__root_span_created(
    fake_backend: Any,
) -> None:
    @tracker.track(create_duplicate_root_span=False)
    def gen(y: str) -> Generator[str, None, None]:
        yield "yielded-1"

    def distributed_node_runner(opik_headers: Any) -> None:
        list(gen("remote-input", opik_distributed_trace_headers=opik_headers))

    @tracker.track
    def f_outer(x: str) -> str:
        distributed_trace_headers = opik_context.get_distributed_trace_headers()
        thread = threading.Thread(
            target=distributed_node_runner,
            args=(distributed_trace_headers,),
        )
        thread.start()
        thread.join()
        return "outer-output"

    f_outer("outer-input")
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    tree = fake_backend.trace_trees[0]
    remote = [span for span in tree.spans[0].spans if span.name == "gen"]
    assert len(remote) == 1
    assert remote[0].output == {"output": "yielded-1"}


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__generator_without_duplicate_root_span__capture_output_disabled__output_not_logged(
    fake_backend: Any,
    is_async: bool,
) -> None:
    generator = _direct_generator_pair(
        is_async, create_duplicate_root_span=False, capture_output=False
    )("generator-input")
    assert _consume_direct(generator, is_async) == ["yielded-1", " yielded-2"]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace(
            None, name="agen" if is_async else "gen", root_span=False
        ),
        fake_backend.trace_trees[0],
    )
