import asyncio
import contextlib
import inspect
import logging
import dataclasses
import functools
import gc
import threading
from typing import Any, AsyncGenerator, Dict, Generator, List

from unittest import mock
import pydantic
import pytest

import opik
from opik import context_storage, opik_context, rest_api, PromptType
from opik.anonymizer import anonymizer
from opik.api_objects import opik_client, trace, prompt
from opik.decorator import base_track_decorator, generator_wrappers, tracker
from .generator_test_helpers import (
    _assert_ended_without_output,
    _drop_async_generator,
    _expected_generator_trace,
    _passthrough,
)
from opik.guardrails import tracing as guardrails_tracing
from ...testlib import (
    ANY_BUT_NONE,
    ANY_STRING,
    FeedbackScoreModel,
    SpanModel,
    TraceModel,
    assert_equal,
)


def test_track__one_nested_function__happyflow(fake_backend):
    @tracker.track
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


def test_track__one_function_without_nesting__inputs_and_outputs_not_captured__inputs_and_outputs_initialized_with_Nones(
    fake_backend,
):
    @tracker.track(capture_output=False, capture_input=False)
    def f(x):
        return "the-output"

    f("the-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input=None,
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input=None,
                output=None,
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


def test_track__one_function_without_nesting__output_is_dict__output_is_wrapped_by_tracker(
    fake_backend,
):
    @tracker.track()
    def f(x):
        return {"some-key": "the-output-value"}

    f("the-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "the-input"},
        output={"some-key": "the-output-value"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "the-input"},
                output={"some-key": "the-output-value"},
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


def test_track__two_nested_functions__happyflow(fake_backend):
    @tracker.track
    def f_inner(z):
        return "inner-output"

    @tracker.track
    def f_middle(y):
        f_inner("inner-input")
        return "middle-output"

    @tracker.track
    def f_outer(x):
        f_middle("middle-input")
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
                        name="f_middle",
                        input={"y": "middle-input"},
                        output={"output": "middle-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="f_inner",
                                input={"z": "inner-input"},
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
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__outer_function_has_two_separate_nested_function__happyflow(
    fake_backend,
):
    @tracker.track
    def f_inner_1(y):
        return "inner-output-1"

    @tracker.track
    def f_inner_2(y):
        return "inner-output-2"

    @tracker.track
    def f_outer(x):
        f_inner_1("inner-input-1")
        f_inner_2("inner-input-2")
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
                        name="f_inner_1",
                        input={"y": "inner-input-1"},
                        output={"output": "inner-output-1"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="sdk",
                    ),
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner_2",
                        input={"y": "inner-input-2"},
                        output={"output": "inner-output-2"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        source="sdk",
                    ),
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__two_traces__happyflow(fake_backend):
    @tracker.track
    def f_1(x):
        return "f1-output"

    @tracker.track
    def f_2(x):
        return "f2-output"

    f_1("f1-input")
    f_2("f2-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="f_1",
            input={"x": "f1-input"},
            output={"output": "f1-output"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="f_1",
                    input={"x": "f1-input"},
                    output={"output": "f1-output"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        ),
        TraceModel(
            id=ANY_BUT_NONE,
            name="f_2",
            input={"x": "f2-input"},
            output={"output": "f2-output"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="f_2",
                    input={"x": "f2-input"},
                    output={"output": "f2-output"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 2

    assert_equal(EXPECTED_TRACE_TREES[0], fake_backend.trace_trees[0])
    assert_equal(EXPECTED_TRACE_TREES[1], fake_backend.trace_trees[1])


def test_track__one_function__error_raised__trace_and_span_finished_correctly__outputs_are_None(
    fake_backend,
):
    @tracker.track
    def f(x):
        raise Exception("error message")

    with pytest.raises(Exception):
        f("the-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "the-input"},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info={
            "exception_type": "Exception",
            "message": "error message",
            "traceback": ANY_STRING,
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "the-input"},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                error_info={
                    "exception_type": "Exception",
                    "message": "error message",
                    "traceback": ANY_STRING,
                },
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__nested_function__error_raised_in_inner_span_but_caught_in_outer_span__only_inner_span_has_error_info(
    fake_backend,
):
    @tracker.track
    def f(x):
        with pytest.raises(Exception):
            f_inner()

        return "the-output"

    @tracker.track
    def f_inner():
        raise Exception("error message")

    f("the-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "the-input"},
        output={"output": "the-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "the-input"},
                output={"output": "the-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={},
                        output=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        error_info={
                            "exception_type": "Exception",
                            "message": "error message",
                            "traceback": ANY_STRING,
                        },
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


def test_track__one_async_function__error_raised__trace_and_span_finished_correctly__outputs_are_None__error_info_is_added(
    fake_backend,
):
    @tracker.track
    async def async_f(x):
        await asyncio.sleep(0.01)
        raise Exception("error message")

    with pytest.raises(Exception):
        asyncio.run(async_f("the-input"))

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_f",
        input={"x": "the-input"},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info={
            "exception_type": "Exception",
            "message": "error message",
            "traceback": ANY_STRING,
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_f",
                input={"x": "the-input"},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                error_info={
                    "exception_type": "Exception",
                    "message": "error message",
                    "traceback": ANY_STRING,
                },
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__nested_calls_in_separate_threads__3_traces_in_result(fake_backend):
    ID_STORAGE: Dict[str, str] = {}

    @tracker.track
    def f_inner(y, thread_id):
        ID_STORAGE[f"f_inner-trace-id-{thread_id}"] = (
            opik_context.get_current_trace_data().id
        )
        ID_STORAGE[f"f_inner-span-id-{thread_id}"] = (
            opik_context.get_current_span_data().id
        )
        return f"inner-output-from-{thread_id}"

    @tracker.track
    def f_outer(x):
        ID_STORAGE["f_outer-trace-id"] = opik_context.get_current_trace_data().id
        ID_STORAGE["f_outer-span-id"] = opik_context.get_current_span_data().id

        t1 = threading.Thread(target=f_inner, args=("inner-input-1", "thread-1"))
        t2 = threading.Thread(target=f_inner, args=("inner-input-2", "thread-2"))
        t1.start()
        t1.join()
        t2.start()
        t2.join()
        return "outer-output"

    f_outer("outer-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ID_STORAGE["f_outer-trace-id"],
            name="f_outer",
            input={"x": "outer-input"},
            output={"output": "outer-output"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ID_STORAGE["f_outer-span-id"],
                    name="f_outer",
                    input={"x": "outer-input"},
                    output={"output": "outer-output"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        ),
        TraceModel(
            id=ID_STORAGE["f_inner-trace-id-thread-1"],
            name="f_inner",
            input={"y": "inner-input-1", "thread_id": "thread-1"},
            output={"output": "inner-output-from-thread-1"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ID_STORAGE["f_inner-span-id-thread-1"],
                    name="f_inner",
                    input={"y": "inner-input-1", "thread_id": "thread-1"},
                    output={"output": "inner-output-from-thread-1"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        ),
        TraceModel(
            id=ID_STORAGE["f_inner-trace-id-thread-2"],
            name="f_inner",
            input={"y": "inner-input-2", "thread_id": "thread-2"},
            output={"output": "inner-output-from-thread-2"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ID_STORAGE["f_inner-span-id-thread-2"],
                    name="f_inner",
                    input={"y": "inner-input-2", "thread_id": "thread-2"},
                    output={"output": "inner-output-from-thread-2"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 3

    trace_outer = EXPECTED_TRACE_TREES[0]
    trace_inner_thread1 = EXPECTED_TRACE_TREES[1]
    trace_inner_thread2 = EXPECTED_TRACE_TREES[2]

    trace_backend_outer = [
        trace for trace in fake_backend.trace_trees if trace.id == trace_outer.id
    ][0]
    trace_backend_inner_thread1 = [
        trace
        for trace in fake_backend.trace_trees
        if trace.id == trace_inner_thread1.id
    ][0]
    trace_backend_inner_thread2 = [
        trace
        for trace in fake_backend.trace_trees
        if trace.id == trace_inner_thread2.id
    ][0]

    assert_equal(expected=trace_outer, actual=trace_backend_outer)
    assert_equal(expected=trace_inner_thread1, actual=trace_backend_inner_thread1)
    assert_equal(expected=trace_inner_thread2, actual=trace_backend_inner_thread2)


def test_track__single_generator_function_tracked__generator_exhausted__happyflow(
    fake_backend,
):
    @tracker.track
    def f(x):
        values = ["yielded-1", " yielded-2", " yielded-3"]
        for value in values:
            yield value

    generator = f("generator-input")
    for _ in generator:
        pass

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "generator-input"},
        output={"output": "yielded-1 yielded-2 yielded-3"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "generator-input"},
                output={"output": "yielded-1 yielded-2 yielded-3"},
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


def test_track__single_generator_function_tracked__consumer_stops_early__span_ended_with_what_was_yielded(
    fake_backend,
):
    # A generator that is not consumed to the end never raises StopIteration, so
    # nothing ended its span and the whole trace was lost: breaking out of the loop
    # produced no trace at all. Stopping early is ordinary for a streamed response.
    @tracker.track
    def f(x):
        values = ["yielded-1", " yielded-2", " yielded-3"]
        for value in values:
            yield value

    generator = f("generator-input")
    for _ in generator:
        break
    del generator
    gc.collect()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__single_generator_function_tracked__closed_explicitly__result_preserved_and_span_ended(
    fake_backend,
):
    def f(x):
        try:
            yield "yielded-1"
        except GeneratorExit:
            return "close-result"

    native_generator = f("generator-input")
    tracked_generator = tracker.track(f)("generator-input")
    assert next(native_generator) == next(tracked_generator) == "yielded-1"

    # The native generator returns a value from close() starting in Python 3.13.
    assert tracked_generator.close() == native_generator.close()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__single_generator_function_tracked__exhausted_then_closed__span_ended_once(
    fake_backend,
):
    # The other half: ending the span on close must not end it a second time.
    @tracker.track
    def f(x):
        values = ["yielded-1", " yielded-2", " yielded-3"]
        for value in values:
            yield value

    generator = f("generator-input")
    assert list(generator) == ["yielded-1", " yielded-2", " yielded-3"]
    generator.close()
    del generator
    gc.collect()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace("yielded-1 yielded-2 yielded-3"),
        fake_backend.trace_trees[0],
    )


def test_track__single_generator_function_tracked__never_iterated__no_span_reported(
    fake_backend,
):
    # No span is created until the first `next()`, so dropping an untouched
    # generator must not invent one.
    @tracker.track
    def f(x):
        yield "yielded-1"

    generator = f("generator-input")
    del generator
    gc.collect()

    tracker.flush_tracker()

    assert fake_backend.trace_trees == []


def test_track__generator_function_behind_functools_wraps_decorator__span_ended_after_last_yield(
    fake_backend,
):
    @tracker.track
    def f_inner():
        return "inner-output"

    @tracker.track
    @_passthrough
    def f(x):
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            f_inner()
            yield value

    assert list(f("generator-input")) == ["yielded-1", " yielded-2", " yielded-3"]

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
    expected = _expected_generator_trace("yielded-1 yielded-2 yielded-3")
    expected.spans[0].spans = [inner_span, inner_span, inner_span]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


def test_track__async_generator_function_behind_functools_wraps_decorator__span_ended_after_last_yield(
    fake_backend,
):
    # Sync wraps on an async generator: decorate-time checks miss it, call-time sees
    # the returned async generator. Same shape as a library decorator over an async gen.
    @tracker.track
    @_passthrough
    async def f(x):
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            await asyncio.sleep(0)
            yield value

    async def consume():
        return [value async for value in f("generator-input")]

    assert asyncio.run(consume()) == ["yielded-1", " yielded-2", " yielded-3"]

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace("yielded-1 yielded-2 yielded-3"),
        fake_backend.trace_trees[0],
    )


@pytest.mark.parametrize("async_context_manager", [False, True], ids=["sync", "async"])
def test_track__contextmanager__still_tracked_as_regular_call(
    fake_backend: Any,
    async_context_manager: bool,
) -> None:
    # `@contextmanager` wraps a generator with functools.wraps; call-time detection
    # must not treat the returned context manager as a generator to track.
    name = "acm" if async_context_manager else "cm"

    @tracker.track
    @contextlib.contextmanager
    def cm(x: str) -> Generator[str, None, None]:
        yield x

    @tracker.track
    @contextlib.asynccontextmanager
    async def acm(x: str) -> AsyncGenerator[str, None]:
        yield x

    async def use_async() -> None:
        async with acm("generator-input") as value:
            assert value == "generator-input"

    if async_context_manager:
        asyncio.run(use_async())
    else:
        with cm("generator-input") as value:
            assert value == "generator-input"

    tracker.flush_tracker()

    context_manager_repr = ANY_STRING.starting_with(
        "<contextlib._AsyncGeneratorContextManager"
        if async_context_manager
        else "<contextlib._GeneratorContextManager"
    )
    expected = TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input={"x": "generator-input"},
        output={"output": context_manager_repr},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name=name,
                input={"x": "generator-input"},
                output={"output": context_manager_repr},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


def test_track__plain_function_returning_generator__span_ended_after_last_yield(
    fake_backend: Any,
) -> None:
    @tracker.track
    def f(items: List[str]) -> Generator[str, None, None]:
        return (x for x in items)

    assert list(f(["yielded-1", " yielded-2", " yielded-3"])) == [
        "yielded-1",
        " yielded-2",
        " yielded-3",
    ]
    tracker.flush_tracker()

    expected = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"items": ["yielded-1", " yielded-2", " yielded-3"]},
        output={"output": "yielded-1 yielded-2 yielded-3"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"items": ["yielded-1", " yielded-2", " yielded-3"]},
                output={"output": "yielded-1 yielded-2 yielded-3"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("returns_async_generator", [False, True])
def test_track__async_function_returning_generator__span_ended_after_last_yield(
    fake_backend: Any,
    returns_async_generator: bool,
) -> None:
    name = "returns_async_gen" if returns_async_generator else "returns_sync_gen"

    @tracker.track
    async def returns_async_gen(x: str) -> AsyncGenerator[str, None]:
        async def inner() -> AsyncGenerator[str, None]:
            for value in ["yielded-1", " yielded-2", " yielded-3"]:
                yield value

        return inner()

    @tracker.track
    async def returns_sync_gen(x: str) -> Generator[str, None, None]:
        return (value for value in ["yielded-1", " yielded-2", " yielded-3"])

    async def consume() -> List[str]:
        if returns_async_generator:
            generator = await returns_async_gen("generator-input")
            first = await generator.__anext__()
            # The span must stay open while the generator is being iterated.
            tracker.flush_tracker()
            assert all(span.end_time is None for span in fake_backend.span_trees)
            return [first] + [value async for value in generator]
        generator = await returns_sync_gen("generator-input")
        first = next(generator)
        tracker.flush_tracker()
        assert all(span.end_time is None for span in fake_backend.span_trees)
        return [first] + list(generator)

    assert asyncio.run(consume()) == ["yielded-1", " yielded-2", " yielded-3"]
    tracker.flush_tracker()

    expected = _expected_generator_trace("yielded-1 yielded-2 yielded-3")
    expected.name = name
    expected.spans[0].name = name
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


_ITERATION_ERROR_INFO = {
    "exception_type": "ValueError",
    "message": "boom",
    "traceback": ANY_STRING,
}


@pytest.mark.parametrize("is_async", [False, True])
def test_track__wrapped_generator__error_raised_while_iterating__span_and_trace_ended_with_error_info(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"
        raise ValueError("boom")

    @tracker.track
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

    expected = _expected_generator_trace("")
    expected.name = "af" if is_async else "f"
    expected.output = None
    expected.error_info = _ITERATION_ERROR_INFO
    expected.spans[0].name = expected.name
    expected.spans[0].output = None
    expected.spans[0].error_info = _ITERATION_ERROR_INFO
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


@pytest.mark.parametrize("close", [False, True], ids=["dropped", "closed"])
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator__never_iterated__span_ended_without_output(
    fake_backend: Any,
    is_async: bool,
    close: bool,
) -> None:
    @tracker.track
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"

    @tracker.track
    @_passthrough
    async def af(x: str) -> AsyncGenerator[str, None]:
        yield "yielded-1"

    if is_async:
        if close:

            async def close_twice() -> None:
                generator = af("generator-input")
                await generator.aclose()
                await generator.aclose()

            asyncio.run(close_twice())
        else:
            asyncio.run(_drop_async_generator(af("generator-input")))
    else:
        generator = f("generator-input")
        if close:
            generator.close()
            generator.close()
        del generator
        gc.collect()

    tracker.flush_tracker()

    _assert_ended_without_output(fake_backend)


def test_track__wrapped_generator__never_iterated_and_still_alive_at_exit__span_ended_by_exit_hook(
    fake_backend: Any,
) -> None:
    @tracker.track
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"

    generator = f("generator-input")
    generator_wrappers._finalize_unfinished_generators()

    tracker.flush_tracker()

    _assert_ended_without_output(fake_backend)
    # Keep `generator` referenced until the exit hook has run.
    del generator


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_track__wrapped_generator__consumer_stops_early__span_ended_with_what_was_yielded(
    fake_backend: Any,
    is_async: bool,
) -> None:
    @tracker.track
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        for value in ["yielded-1", " yielded-2", " yielded-3"]:
            yield value

    @tracker.track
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

    expected = _expected_generator_trace("yielded-1")
    if is_async:
        expected.name = "af"
        expected.spans[0].name = "af"
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected, fake_backend.trace_trees[0])


@pytest.mark.parametrize("failing_call", ["pop_end_candidates", "attach_started_span"])
def test_track__wrapped_generator__tracking_handover_fails__raw_generator_returned_and_error_logged(
    fake_backend: Any,
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
    failing_call: str,
) -> None:
    @tracker.track
    @_passthrough
    def f(x: str) -> Generator[str, None, None]:
        yield "yielded-1"

    target = (
        base_track_decorator
        if failing_call == "pop_end_candidates"
        else generator_wrappers.SyncTrackedGenerator
    )
    monkeypatch.setattr(
        target, failing_call, mock.Mock(side_effect=RuntimeError("tracking failed"))
    )

    with caplog.at_level(logging.ERROR, logger="opik"):
        generator = f("generator-input")

    # The caller gets the generator itself, and the call's span is not left on the context.
    assert inspect.isgenerator(generator)
    assert list(generator) == ["yielded-1"]
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None
    assert "tracking failed" in caplog.text
    assert "Unexpected exception happened when tried to finalize span" in caplog.text


@pytest.mark.asyncio
async def test_track__async_generator_function_tracked__consumer_stops_early__span_ended_with_what_was_yielded(
    fake_backend,
):
    cleaned_up = []

    @tracker.track
    async def f(x):
        try:
            values = ["yielded-1", " yielded-2", " yielded-3"]
            for value in values:
                yield value
        finally:
            cleaned_up.append("closed")

    generator = f("generator-input")
    async for _ in generator:
        break
    del generator
    gc.collect()
    # The dropped wrapper schedules `aclose()` on the loop; let it run.
    for _ in range(10):
        await asyncio.sleep(0)

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__single_generator_function_tracked__error_raised_during_the_generator_work__span_and_trace_finished_correctly__error_info_provided(
    fake_backend,
):
    @tracker.track
    def f(x):
        raise Exception("error message")
        yield

    generator = f("generator-input")

    with pytest.raises(Exception):
        for _ in generator:
            pass

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "generator-input"},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info={
            "exception_type": "Exception",
            "message": "error message",
            "traceback": ANY_STRING,
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "generator-input"},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                error_info={
                    "exception_type": "Exception",
                    "message": "error message",
                    "traceback": ANY_STRING,
                },
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__generator_function_tracked__generator_exhausted_in_another_tracked_function__generator_span_started_and_ended_with_generator_exhausting(
    fake_backend,
):
    @tracker.track
    def f_inner(z, generator):
        for _ in generator:
            pass

        return "inner-output"

    @tracker.track
    def gen_f(y):
        values = ["yielded-1", " yielded-2", " yielded-3"]
        for value in values:
            yield value

    @tracker.track
    def f_outer(x):
        generator = gen_f("generator-input")
        f_inner("inner-input", generator)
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
                        input={"z": "inner-input", "generator": ANY_BUT_NONE},
                        output={"output": "inner-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="gen_f",
                                input={"y": "generator-input"},
                                output={"output": "yielded-1 yielded-2 yielded-3"},
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                spans=[],
                                source="sdk",
                            ),
                        ],
                        source="sdk",
                    ),
                ],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__generator_function_tracked__generator_exhausted_in_another_tracked_function__generator_span_started_and_ended_with_generator_exhausting__span_from_tracked_function_inside_generator_attached_to_generator_span(
    fake_backend,
):
    @tracker.track
    def f_inner(z, generator):
        for _ in generator:
            pass

        return "inner-output"

    @tracker.track
    def f_called_inside_generator():
        return "f-called-inside-generator-output"

    @tracker.track
    def gen_f(y):
        f_called_inside_generator()
        values = ["yielded-1", " yielded-2", " yielded-3"]
        for value in values:
            yield value

    @tracker.track
    def f_outer(x):
        generator = gen_f("generator-input")
        f_inner("inner-input", generator)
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
                        input={"z": "inner-input", "generator": ANY_BUT_NONE},
                        output={"output": "inner-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="gen_f",
                                input={"y": "generator-input"},
                                output={"output": "yielded-1 yielded-2 yielded-3"},
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                spans=[
                                    SpanModel(
                                        id=ANY_BUT_NONE,
                                        name="f_called_inside_generator",
                                        input={},
                                        output={
                                            "output": "f-called-inside-generator-output"
                                        },
                                        start_time=ANY_BUT_NONE,
                                        end_time=ANY_BUT_NONE,
                                        spans=[],
                                        source="sdk",
                                    ),
                                ],
                                source="sdk",
                            ),
                        ],
                        source="sdk",
                    ),
                ],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__single_async_function_tracked__happyflow(
    fake_backend,
):
    @tracker.track
    async def async_f(x):
        await asyncio.sleep(0.01)
        return "the-output"

    assert asyncio.run(async_f("the-input")) == "the-output"

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_f",
        input={"x": "the-input"},
        output={"output": "the-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_f",
                input={"x": "the-input"},
                output={"output": "the-output"},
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


def test_track__nested_async_function_tracked__happyflow(
    fake_backend,
):
    @tracker.track
    async def async_f_inner(y):
        await asyncio.sleep(0.01)
        return "inner-output"

    @tracker.track
    async def async_f_outer(x):
        await async_f_inner("inner-input")
        return "outer-output"

    assert asyncio.run(async_f_outer("outer-input")) == "outer-output"

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_f_outer",
        input={"x": "outer-input"},
        output={"output": "outer-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_f_outer",
                input={"x": "outer-input"},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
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
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__top_level_single_async_generator_function_tracked__generator_exhausted__happyflow(
    fake_backend,
):
    @tracker.track
    async def async_generator(x):
        await asyncio.sleep(0.01)

        for item in ["yielded-1", " yielded-2", " yielded-3"]:
            yield item

    async def async_generator_user():
        gen = async_generator("generator-input")
        async for _ in gen:
            pass

    asyncio.run(async_generator_user())

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_generator",
        input={"x": "generator-input"},
        output={"output": "yielded-1 yielded-2 yielded-3"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_generator",
                input={"x": "generator-input"},
                output={"output": "yielded-1 yielded-2 yielded-3"},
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


def test_track__top_level_async_generator_function_tracked__generator_has_another_tracked_function_inside__nested_function_attached_to_generator_span_and_trace(
    fake_backend,
):
    @tracker.track
    async def some_async_work():
        await asyncio.sleep(0.001)

    @tracker.track
    async def async_generator(x):
        await some_async_work()

        for item in ["yielded-1", " yielded-2", " yielded-3"]:
            yield item

    async def async_generator_user():
        gen = async_generator("generator-input")
        async for _ in gen:
            pass

    asyncio.run(async_generator_user())

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_generator",
        input={"x": "generator-input"},
        output={"output": "yielded-1 yielded-2 yielded-3"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_generator",
                input={"x": "generator-input"},
                output={"output": "yielded-1 yielded-2 yielded-3"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="some_async_work",
                        input={},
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


def test_track__async_generator_inside_another_tracked_function__happyflow(
    fake_backend,
):
    @tracker.track
    async def async_generator(y):
        await asyncio.sleep(0.01)

        for item in ["yielded-1", " yielded-2", " yielded-3"]:
            yield item

    @tracker.track
    async def async_generator_user(x):
        async for _ in async_generator("generator-input"):
            pass

        return "generator-user-output"

    asyncio.run(async_generator_user("generator-user-input"))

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
                name="async_generator_user",
                input={"x": "generator-user-input"},
                output={"output": "generator-user-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="async_generator",
                        input={"y": "generator-input"},
                        output={"output": "yielded-1 yielded-2 yielded-3"},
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


def test_track__async_generator_inside_another_tracked_function__another_tracked_function_called_inside_generator_and_attached_to_its_span(
    fake_backend,
):
    @tracker.track
    async def some_async_work():
        await asyncio.sleep(0.001)

    @tracker.track
    async def async_generator(y):
        await some_async_work()

        for item in ["yielded-1", " yielded-2", " yielded-3"]:
            yield item

    @tracker.track
    async def async_generator_user(x):
        async for _ in async_generator("generator-input"):
            pass

        return "generator-user-output"

    asyncio.run(async_generator_user("generator-user-input"))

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
                name="async_generator_user",
                input={"x": "generator-user-input"},
                output={"output": "generator-user-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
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
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__distributed_tracing_with_headers__tracing_is_performed_in_2_threads__all_data_is_saved_in_1_trace_tree(
    fake_backend,
):
    @tracker.track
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


def test_track__trace_already_created_not_by_decorator__decorator_just_attaches_new_span_to_it__trace_is_not_popped_from_context_in_the_end(
    fake_backend,
):
    @tracker.track
    def f(x):
        return "f-output"

    client = opik_client.get_global_client()
    trace_data = trace.TraceData(
        id="manually-created-trace-id",
        name="manually-created-trace",
        input={"input": "input-of-manually-created-trace"},
    )
    context_storage.set_trace_data(trace_data)

    f("f-input")

    context_storage.pop_trace_data()

    # Send create-trace message manually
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
                name="f",
                input={"x": "f-input"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_and_trace_updated_via_opik_context(fake_backend):
    @tracker.track
    def f(x):
        opik_context.update_current_span(
            name="span-name",
            metadata={"span-metadata-key": "span-metadata-value"},
            total_cost=0.42,
            model="gpt-3.5-turbo",
            provider="openai",
            error_info={
                "exception_type": "CustomError",
                "message": "custom error message",
                "traceback": "custom traceback",
            },
        )
        opik_context.update_current_trace(
            name="trace-name",
            metadata={"trace-metadata-key": "trace-metadata-value"},
            thread_id="some-thread-id",
        )

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="trace-name",
        input={"x": "f-input"},
        metadata={"trace-metadata-key": "trace-metadata-value"},
        output={"output": "f-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        thread_id="some-thread-id",
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="span-name",
                input={"x": "f-input"},
                metadata={"span-metadata-key": "span-metadata-value"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                total_cost=0.42,
                spans=[],
                model="gpt-3.5-turbo",
                provider="openai",
                error_info={
                    "exception_type": "CustomError",
                    "message": "custom error message",
                    "traceback": "custom traceback",
                },
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_and_trace_input_output_updated_via_opik_context(fake_backend):
    @tracker.track
    def f(x):
        opik_context.update_current_span(
            input={"span-input-key": "span-input-value"},
            output={"span-output-key": "span-output-value"},
        )
        opik_context.update_current_trace(
            input={"trace-input-key": "trace-input-value"},
            output={"trace-output-key": "trace-output-value"},
        )

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input", "trace-input-key": "trace-input-value"},
        output={"trace-output-key": "trace-output-value"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input", "span-input-key": "span-input-value"},
                output={"span-output-key": "span-output-value"},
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


def test_track__trace_output_key_set_via_opik_context_collides_with_return_value__explicit_value_kept(
    fake_backend,
):
    @dataclasses.dataclass
    class Result:
        text: str
        extra: int

    @tracker.track
    def f(x):
        opik_context.update_current_trace(output={"output": "explicit-output"})
        return Result(text="returned-text", extra=1)

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input"},
        output={"output": "explicit-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input"},
                output={"output": {"text": "returned-text", "extra": 1}},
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


def test_track__span_output_key_set_via_opik_context_collides_with_return_value__explicit_value_kept(
    fake_backend,
):
    @tracker.track
    def f_inner(x):
        opik_context.update_current_span(output={"output": "explicit-output"})
        return "returned-output"

    @tracker.track
    def f_outer(x):
        return f_inner(x)

    f_outer("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={"x": "f-input"},
        output={"output": "returned-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={"x": "f-input"},
                output={"output": "returned-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={"x": "f-input"},
                        output={"output": "explicit-output"},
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


def test_track__dict_returned_with_key_set_via_opik_context__only_explicit_output_logged(
    fake_backend,
):
    @tracker.track
    def f(x):
        opik_context.update_current_span(output={"answer": "explicit-answer"})
        return {"answer": "returned-answer", "sources": ["doc-1"]}

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input"},
        output={"answer": "returned-answer", "sources": ["doc-1"]},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input"},
                output={"answer": "explicit-answer"},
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


def test_track__guardrail_returns_pydantic_model_with_key_set_via_opik_context__only_explicit_output_logged(
    fake_backend,
):
    class CheckResult(pydantic.BaseModel):
        validation_passed: bool
        reason: str

    @guardrails_tracing.GuardrailsTrackDecorator().track
    def check(generation):
        opik_context.update_current_span(output={"reason": "explicit-reason"})
        return CheckResult(validation_passed=True, reason="returned-reason")

    check(generation="some text")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="Guardrail",
        input={"generation": "some text"},
        output={"validation_passed": True, "reason": "returned-reason"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="Guardrail",
                type="guardrail",
                input={"generation": "some text"},
                output={"reason": "explicit-reason"},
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


def test_track__async_function_output_key_set_via_opik_context_collides_with_return_value__explicit_value_kept(
    fake_backend,
):
    @tracker.track
    async def async_f(x):
        opik_context.update_current_span(output={"output": "explicit-output"})
        return "returned-output"

    asyncio.run(async_f("f-input"))
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_f",
        input={"x": "f-input"},
        output={"output": "returned-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="async_f",
                input={"x": "f-input"},
                output={"output": "explicit-output"},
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


def test_track__generator_output_key_set_via_opik_context_collides_with_yielded_values__explicit_value_kept(
    fake_backend,
):
    @tracker.track
    def f(x):
        opik_context.update_current_span(output={"output": "explicit-output"})
        for value in ["yielded-1", " yielded-2"]:
            yield value

    for _ in f("generator-input"):
        pass
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "generator-input"},
        output={"output": "yielded-1 yielded-2"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "generator-input"},
                output={"output": "explicit-output"},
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


def test_track__span_and_trace_updated_via_opik_context_with_feedback_scores__feedback_scores_are_also_logged(
    fake_backend,
):
    @tracker.track
    def f(x):
        opik_context.update_current_span(
            name="span-name",
            feedback_scores=[{"name": "span-score-name", "value": 0.5}],
        )
        opik_context.update_current_trace(
            name="trace-name",
            feedback_scores=[{"name": "trace-score-name", "value": 0.75}],
        )

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="trace-name",
        input={"x": "f-input"},
        output={"output": "f-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        feedback_scores=[
            FeedbackScoreModel(id=ANY_BUT_NONE, name="trace-score-name", value=0.75)
        ],
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="span-name",
                input={"x": "f-input"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                feedback_scores=[
                    FeedbackScoreModel(
                        id=ANY_BUT_NONE, name="span-score-name", value=0.5
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__update_current_span_with_error_info_then_exception_raised__exception_error_info_overrides_update_error_info(
    fake_backend,
):
    @tracker.track
    def f(x):
        opik_context.update_current_span(
            error_info={
                "exception_type": "ManualError",
                "message": "manually set error",
                "traceback": "manual traceback",
            }
        )
        # After setting error_info manually, raise an exception
        raise ValueError("actual exception message")

    with pytest.raises(ValueError):
        f("the-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "the-input"},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info={
            "exception_type": "ValueError",
            "message": "actual exception message",
            "traceback": ANY_STRING,
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "the-input"},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                error_info={
                    "exception_type": "ValueError",
                    "message": "actual exception message",
                    "traceback": ANY_STRING,
                },
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_tracker__ignore_list_was_passed__ignored_inputs_are_not_logged(fake_backend):
    @tracker.track(ignore_arguments=["a", "c", "e", "unknown_argument"])
    def f(a, b, c=3, d=4, e=5):
        return {"some-key": "the-output-value"}

    f(1, 2)
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"b": 2, "d": 4},
        output={"some-key": "the-output-value"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"b": 2, "d": 4},
                output={"some-key": "the-output-value"},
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


def test_tracker__ignore_list_was_passed__arguments_passed_through_kwargs_are_not_logged(
    fake_backend,
):
    # Arguments that land in **kwargs are captured as one nested dict, which the
    # ignore list used to leave untouched, so e.g. an api_key was still logged.
    @tracker.track(ignore_arguments=["api_key"])
    def f(prompt, **kwargs):
        return {"some-key": "the-output-value"}

    f("hi", api_key="sk-secret", temperature=0)
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    expected_input = {"prompt": "hi", "kwargs": {"temperature": 0}}
    assert fake_backend.trace_trees[0].input == expected_input
    assert fake_backend.trace_trees[0].spans[0].input == expected_input


def test_tracker__ignore_list_was_passed__regular_parameter_named_kwargs__its_dict_is_logged_as_is(
    fake_backend,
):
    # Only the **kwargs dict is filtered, not a regular parameter that happens
    # to be named "kwargs".
    @tracker.track(ignore_arguments=["api_key"])
    def f(prompt, kwargs):
        return {"some-key": "the-output-value"}

    f("hi", {"api_key": "not-a-secret", "temperature": 0})
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    expected_input = {
        "prompt": "hi",
        "kwargs": {"api_key": "not-a-secret", "temperature": 0},
    }
    assert fake_backend.trace_trees[0].input == expected_input
    assert fake_backend.trace_trees[0].spans[0].input == expected_input


def test_tracker__ignore_list_was_passed__function_does_not_have_any_arguments__input_dicts_are_empty(
    fake_backend,
):
    @tracker.track(ignore_arguments=["a", "c", "e", "unknown_argument"])
    def f():
        return {"some-key": "the-output-value"}

    f()
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={},
        output={"some-key": "the-output-value"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={},
                output={"some-key": "the-output-value"},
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


def test_track__function_called_with_wrong_arguments__trace_is_still_created_with_attached_type_error__inputs_captured_in_another_format(
    fake_backend,
):
    @tracker.track
    def f(x):
        return "the-output"

    with pytest.raises(TypeError):
        f(y=5)

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"args": list(), "kwargs": {"y": 5}},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info={
            "exception_type": "TypeError",
            "traceback": ANY_STRING,
            "message": ANY_STRING,
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"args": list(), "kwargs": {"y": 5}},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                error_info={
                    "exception_type": "TypeError",
                    "traceback": ANY_STRING,
                    "message": ANY_STRING,
                },
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_usage_updated__openai_format(fake_backend):
    @tracker.track
    def f(x):
        opik_context.update_current_span(
            usage={
                "completion_tokens": 10,
                "prompt_tokens": 20,
                "total_tokens": 30,
            },
            provider="openai",
        )

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input"},
        output={"output": "f-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                provider="openai",
                usage={
                    "completion_tokens": 10,
                    "prompt_tokens": 20,
                    "total_tokens": 30,
                    "original_usage.completion_tokens": 10,
                    "original_usage.prompt_tokens": 20,
                    "original_usage.total_tokens": 30,
                },
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_updated_with_prompts__happy_flow(fake_backend):
    prompts = [
        prompt.Prompt.from_fern_prompt_version(
            name="system_prompt",
            prompt_version=rest_api.PromptVersionDetail(
                template="""You are a helpful assistant that helps with research of the specific topic.""",
                commit="asdb123",
                type=PromptType.MUSTACHE,
            ),
        ),
        prompt.Prompt.from_fern_prompt_version(
            name="user_prompt",
            prompt_version=rest_api.PromptVersionDetail(
                template="""Research more details about the topic.""",
                type=PromptType.MUSTACHE,
            ),
        ),
    ]

    @tracker.track
    def f(x):
        opik_context.update_current_span(prompts=prompts)

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    expected_prompts = [p.__internal_api__to_info_dict__() for p in prompts]

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input"},
        output={"output": "f-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                metadata={"opik_prompts": expected_prompts},
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_updated_with_prompts_and_shared_metadata__prompts_not_linked_to_next_span(
    fake_backend,
):
    prompts = [
        prompt.Prompt.from_fern_prompt_version(
            name="system_prompt",
            prompt_version=rest_api.PromptVersionDetail(
                template="You are a helpful assistant.",
                commit="asdb123",
                type=PromptType.MUSTACHE,
            ),
        ),
    ]
    shared_metadata = {"team": "search"}

    @tracker.track
    def f_with_prompt():
        opik_context.update_current_span(metadata=shared_metadata, prompts=prompts)

    @tracker.track
    def f_without_prompt():
        opik_context.update_current_span(metadata=shared_metadata)

    @tracker.track
    def f_outer():
        f_with_prompt()
        f_without_prompt()

    f_outer()
    tracker.flush_tracker()

    expected_prompts = [p.__internal_api__to_info_dict__() for p in prompts]

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={},
        output=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={},
                output=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_with_prompt",
                        input={},
                        output=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        metadata={"team": "search", "opik_prompts": expected_prompts},
                        source="sdk",
                    ),
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_without_prompt",
                        input={},
                        output=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        metadata={"team": "search"},
                        source="sdk",
                    ),
                ],
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
    assert shared_metadata == {"team": "search"}


def test_track__trace_updated_with_prompts__happy_flow(fake_backend):
    prompts = [
        prompt.Prompt.from_fern_prompt_version(
            name="system_prompt",
            prompt_version=rest_api.PromptVersionDetail(
                template="""You are a helpful assistant that helps with research of the specific topic.""",
                commit="asdb123",
                type=PromptType.MUSTACHE,
            ),
        ),
        prompt.Prompt.from_fern_prompt_version(
            name="user_prompt",
            prompt_version=rest_api.PromptVersionDetail(
                template="""Research more details about the topic.""",
                type=PromptType.MUSTACHE,
            ),
        ),
    ]

    @tracker.track
    def f(x):
        opik_context.update_current_trace(prompts=prompts)

        return "f-output"

    f("f-input")
    tracker.flush_tracker()

    expected_prompts = [p.__internal_api__to_info_dict__() for p in prompts]

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "f-input"},
        output={"output": "f-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        metadata={"opik_prompts": expected_prompts},
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "f-input"},
                output={"output": "f-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__function_called_with_mutable_input_which_changed_afterward__check_span_and_trace_inputs_are_not_affected(
    fake_backend,
):
    @tracker.track
    def f(x):
        return "the-output"

    messages = [
        {"role": "system", "content": "You are a helpful assistant."},
        {"role": "user", "content": "Hello"},
    ]
    f(messages)

    # mutate input data to see if it affects the trace and spans input's created
    messages.append(
        {
            "unrelated": "unrelated",
        }
    )
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={
            "x": [
                {"content": "You are a helpful assistant.", "role": "system"},
                {"content": "Hello", "role": "user"},
            ]
        },
        output={"output": "the-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={
                    "x": [
                        {"content": "You are a helpful assistant.", "role": "system"},
                        {"content": "Hello", "role": "user"},
                    ]
                },
                output={"output": "the-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]

    assert_equal(EXPECTED_TRACE_TREE, trace_tree)


def test_track__using_distributed_headers__spans_are_created_correctly(fake_backend):
    @tracker.track
    def inner_function_in_thread(x):
        return "inner_function_in_thread-output"

    @tracker.track
    def top_function_in_thread(x):
        inner_function_in_thread(x)
        return "top_function_in_thread-output"

    @tracker.track
    def do_distributed_trace(x):
        headers = opik_context.get_distributed_trace_headers()

        t = threading.Thread(
            target=top_function_in_thread,
            kwargs={
                "x": "inner_function_in_thread-input",
                "opik_distributed_trace_headers": headers,
            },
        )
        t.start()
        t.join()

        return "do_distributed_trace-output"

    do_distributed_trace("do_distributed_trace-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="do_distributed_trace",
        input={"x": "do_distributed_trace-input"},
        output={"output": "do_distributed_trace-output"},
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="do_distributed_trace",
                input={"x": "do_distributed_trace-input"},
                output={"output": "do_distributed_trace-output"},
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        name="top_function_in_thread",
                        input={"x": "inner_function_in_thread-input"},
                        output={"output": "top_function_in_thread-output"},
                        end_time=ANY_BUT_NONE,
                        spans=[
                            SpanModel(
                                id=ANY_BUT_NONE,
                                start_time=ANY_BUT_NONE,
                                name="inner_function_in_thread",
                                input={"x": "inner_function_in_thread-input"},
                                output={"output": "inner_function_in_thread-output"},
                                end_time=ANY_BUT_NONE,
                                source="sdk",
                            )
                        ],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]

    assert_equal(EXPECTED_TRACE_TREE, trace_tree)


def test_track__using_distributed_headers__through_node__spans_are_created_correctly(
    fake_backend,
):
    @tracker.track
    def inner_function_in_thread(x):
        return "inner_function_in_thread-output"

    def node(x, opik_headers):
        inner_function_in_thread(x, opik_distributed_trace_headers=opik_headers)
        return "node-output"

    @tracker.track
    def do_distributed_trace(x):
        headers = opik_context.get_distributed_trace_headers()

        t = threading.Thread(
            target=node,
            kwargs={
                "x": "inner_function_in_thread-input",
                "opik_headers": headers,
            },
        )
        t.start()
        t.join()

        return "do_distributed_trace-output"

    do_distributed_trace("do_distributed_trace-input")

    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="do_distributed_trace",
        input={"x": "do_distributed_trace-input"},
        output={"output": "do_distributed_trace-output"},
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="do_distributed_trace",
                input={"x": "do_distributed_trace-input"},
                output={"output": "do_distributed_trace-output"},
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        name="inner_function_in_thread",
                        input={"x": "inner_function_in_thread-input"},
                        output={"output": "inner_function_in_thread-output"},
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

    trace_tree = fake_backend.trace_trees[0]
    assert_equal(EXPECTED_TRACE_TREE, trace_tree)


def test_track__functools_partial_function__function_name_extracted_correctly(
    fake_backend,
):
    """Test that functools.partial functions are tracked with the correct function name"""

    def base_task(conversation_id, project_name, extra_param="default"):
        return f"Processing {conversation_id} in {project_name} with {extra_param}"

    # Create a partial function (similar to the user's use case that was crashing)
    partial_task = functools.partial(base_task, project_name="test-project")

    # Decorate the partial function
    tracked_partial_task = tracker.track(partial_task)

    # Execute the partial function
    tracked_partial_task("test-conversation", extra_param="test-extra")

    tracker.flush_tracker()

    # Verify the function name is correctly extracted from the underlying function
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="base_task",  # Should be the name of the underlying function, not "partial"
        input={
            "conversation_id": "test-conversation",
            "project_name": "test-project",  # Partial args are included in the input
            "extra_param": "test-extra",
        },
        output={
            "output": "Processing test-conversation in test-project with test-extra"
        },
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="base_task",  # Should be the name of the underlying function
                input={
                    "conversation_id": "test-conversation",
                    "project_name": "test-project",  # Partial args are included in the input
                    "extra_param": "test-extra",
                },
                output={
                    "output": "Processing test-conversation in test-project with test-extra"
                },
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


def test_track__environment_parameter__propagated_to_trace_and_root_span(fake_backend):
    @tracker.track(environment="production")
    def f(x):
        return "output"

    f("input")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "input"},
        output={"output": "output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        environment="production",
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "input"},
                output={"output": "output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                environment="production",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__environment_parameter__nested_spans_inherit_environment(fake_backend):
    @tracker.track
    def f_inner(x):
        return "inner-output"

    @tracker.track(environment="staging")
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
        environment="staging",
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={"x": "outer-input"},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                environment="staging",
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={"x": "inner-input"},
                        output={"output": "inner-output"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                        environment="staging",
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


def test_track__generator_closed__underlying_generator_cleanup_runs(fake_backend):
    # `close()` must actually close the wrapped generator, not just end the span:
    # the `finally` inside the user's generator is what releases their resources.
    cleaned_up = []

    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            cleaned_up.append("closed")

    generator = f("generator-input")
    next(iter(generator))
    generator.close()

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_track__async_generator_closed__underlying_generator_cleanup_runs(
    fake_backend,
):
    # The async half of the same contract, driven through `aclose()` rather than
    # relying on garbage collection.
    cleaned_up = []

    @tracker.track
    async def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            cleaned_up.append("closed")

    generator = f("generator-input")
    await generator.__anext__()
    await generator.aclose()

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__generator_closed_early_inside_tracked_consumer__cleanup_updates_generator_span(
    fake_backend,
):
    # Closing runs the generator's `finally`, which must see the generator's span as
    # current, as each `next()` does, not the span of the function closing it.
    @tracker.track
    def stream():
        try:
            yield "token"
        finally:
            opik_context.update_current_span(metadata={"stream_closed": True})

    @tracker.track
    def consumer():
        generator = stream()
        next(generator)
        generator.close()

    consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    consumer_span = fake_backend.trace_trees[0].spans[0]
    stream_span = consumer_span.spans[0]
    assert stream_span.name == "stream"
    assert stream_span.metadata == {"stream_closed": True}
    assert consumer_span.metadata is None


@pytest.mark.asyncio
async def test_track__async_generator_closed_early_inside_tracked_consumer__cleanup_updates_generator_span(
    fake_backend,
):
    @tracker.track
    async def stream():
        try:
            yield "token"
        finally:
            opik_context.update_current_span(metadata={"stream_closed": True})

    @tracker.track
    async def consumer():
        generator = stream()
        await generator.__anext__()
        await generator.aclose()

    await consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    consumer_span = fake_backend.trace_trees[0].spans[0]
    stream_span = consumer_span.spans[0]
    assert stream_span.name == "stream"
    assert stream_span.metadata == {"stream_closed": True}
    assert consumer_span.metadata is None


@pytest.mark.parametrize("read_again", [False, True])
def test_track__generator_exhausted_then_dropped_inside_tracked_consumer__consumer_span_kept_on_context(
    fake_backend,
    read_again,
):
    # The span of an exhausted generator is already ended, so closing it must not
    # push it back onto the context: popping an ended span would take the
    # consumer's span with it, and later calls would lose their parent.
    @tracker.track
    def stream():
        yield "token"

    @tracker.track
    def after_stream():
        return "after-output"

    @tracker.track
    def consumer():
        generator = stream()
        assert list(generator) == ["token"]
        if read_again:
            assert next(generator, None) is None
        del generator
        after_stream()
        return "consumer-output"

    consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.output == {"output": "consumer-output"}
    assert [span.name for span in trace_tree.spans] == ["consumer"]
    assert [span.name for span in trace_tree.spans[0].spans] == [
        "stream",
        "after_stream",
    ]


@pytest.mark.asyncio
@pytest.mark.parametrize("read_again", [False, True])
async def test_track__async_generator_exhausted_then_closed_inside_tracked_consumer__consumer_span_kept_on_context(
    fake_backend,
    read_again,
):
    @tracker.track
    async def stream():
        yield "token"

    @tracker.track
    async def after_stream():
        return "after-output"

    @tracker.track
    async def consumer():
        generator = stream()
        assert [item async for item in generator] == ["token"]
        if read_again:
            assert await anext(generator, None) is None
        await generator.aclose()
        await after_stream()
        return "consumer-output"

    await consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.output == {"output": "consumer-output"}
    assert [span.name for span in trace_tree.spans] == ["consumer"]
    assert [span.name for span in trace_tree.spans[0].spans] == [
        "stream",
        "after_stream",
    ]


def test_track__generator_dropped_early_inside_tracked_consumer__cleanup_updates_generator_span(
    fake_backend,
):
    # Dropping the wrapper closes it from `__del__`, so the generator's cleanup must
    # run in its own span here too, without disturbing the consumer's span.
    @tracker.track
    def stream():
        try:
            yield "token"
        finally:
            opik_context.update_current_span(metadata={"stream_closed": True})

    @tracker.track
    def after_stream():
        return "after-output"

    @tracker.track
    def consumer():
        generator = stream()
        next(generator)
        del generator
        gc.collect()
        after_stream()

    consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    consumer_span = fake_backend.trace_trees[0].spans[0]
    assert [span.name for span in consumer_span.spans] == ["stream", "after_stream"]
    assert consumer_span.spans[0].metadata == {"stream_closed": True}
    assert consumer_span.metadata is None


@pytest.mark.asyncio
async def test_track__async_generator_dropped_early_inside_tracked_consumer__cleanup_updates_generator_span(
    fake_backend,
):
    @tracker.track
    async def stream():
        try:
            yield "token"
        finally:
            opik_context.update_current_span(metadata={"stream_closed": True})

    @tracker.track
    async def after_stream():
        return "after-output"

    @tracker.track
    async def consumer():
        generator = stream()
        await generator.__anext__()
        del generator
        gc.collect()
        # The dropped wrapper schedules `aclose()` on the loop; let it run.
        for _ in range(10):
            await asyncio.sleep(0)
        await after_stream()

    await consumer()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    consumer_span = fake_backend.trace_trees[0].spans[0]
    assert [span.name for span in consumer_span.spans] == ["stream", "after_stream"]
    assert consumer_span.spans[0].metadata == {"stream_closed": True}
    assert consumer_span.metadata is None


def test_track__generator_closed_after_tracked_consumer_returned__cleanup_updates_generator_span(
    fake_backend,
):
    @tracker.track
    def stream():
        try:
            yield "token"
        finally:
            opik_context.update_current_span(metadata={"stream_closed": True})

    @tracker.track
    def consumer():
        generator = stream()
        next(generator)
        return generator

    generator = consumer()
    generator.close()
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    consumer_span = fake_backend.trace_trees[0].spans[0]
    assert [span.name for span in consumer_span.spans] == ["stream"]
    assert consumer_span.spans[0].metadata == {"stream_closed": True}
    assert consumer_span.metadata is None


def test_track__generator_cleanup_raises_on_close__error_recorded_on_span(fake_backend):
    # A generator whose `finally` fails during close must not be reported as a span
    # that succeeded. Ending on close would otherwise record the partial output with
    # no error at all, and the cleanup failure would be the only thing lost.
    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            raise ValueError("cleanup failed")

    generator = f("generator-input")
    next(iter(generator))

    with pytest.raises(ValueError, match="cleanup failed"):
        generator.close()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    assert trace.error_info["exception_type"] == "ValueError"
    assert trace.error_info["message"] == "cleanup failed"
    assert trace.spans[0].error_info["exception_type"] == "ValueError"


def test_track__generator_cleanup_raises_when_dropped__error_recorded_on_span(
    fake_backend,
):
    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            raise ValueError("cleanup failed")

    generator = f("generator-input")
    next(iter(generator))
    del generator
    gc.collect()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    assert trace.error_info["exception_type"] == "ValueError"
    assert trace.spans[0].error_info["exception_type"] == "ValueError"


@pytest.mark.asyncio
async def test_track__async_generator_cleanup_raises_when_dropped__error_recorded_on_span(
    fake_backend,
):
    @tracker.track
    async def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            raise ValueError("cleanup failed")

    generator = f("generator-input")
    await generator.__anext__()
    del generator
    gc.collect()
    for _ in range(10):
        await asyncio.sleep(0)

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    assert trace.error_info["exception_type"] == "ValueError"
    assert trace.spans[0].error_info["exception_type"] == "ValueError"


def test_track__async_generator_dropped_at_loop_shutdown__span_ended(fake_backend):
    # asyncio.run() cancels the scheduled aclose() when it shuts the loop down.
    cleaned_up = []

    @tracker.track
    async def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            cleaned_up.append(True)

    async def main():
        async for _ in f("generator-input"):
            break

    asyncio.run(main())
    gc.collect()
    tracker.flush_tracker()

    assert cleaned_up == [True]
    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__generator_cleanup_interrupted_on_close__error_recorded_on_span(
    fake_backend,
):
    # Not every cleanup failure is an Exception; the span must still be ended.
    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            raise KeyboardInterrupt()

    generator = f("generator-input")
    next(iter(generator))

    with pytest.raises(KeyboardInterrupt):
        generator.close()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    assert trace.error_info["exception_type"] == "KeyboardInterrupt"
    assert trace.spans[0].error_info["exception_type"] == "KeyboardInterrupt"


def test_track__generator_still_alive_at_exit__closed_by_exit_hook(fake_backend):
    # `__del__` does not run for objects alive at interpreter exit, so the atexit
    # hook has to end these spans before the client's own exit-time flush.
    cleaned_up = []

    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
            yield " yielded-2"
        finally:
            cleaned_up.append("closed")

    generator = f("generator-input")
    next(iter(generator))

    generator_wrappers._finalize_unfinished_generators()

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__generator_used_as_context_manager__body_raises__error_propagated_and_recorded_on_span(
    fake_backend,
):
    # `contextlib.contextmanager` delivers an error raised in the `with` body
    # through `generator.throw()`, so the wrapper must offer it, as a generator
    # does. Without it the user's error was replaced by an AttributeError, their
    # cleanup only ran when the wrapper was garbage-collected, and the span was
    # reported as a success.
    cleaned_up = []

    @contextlib.contextmanager
    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
        finally:
            cleaned_up.append("closed")

    with pytest.raises(ValueError, match="with-body failed"):
        with f("generator-input"):
            raise ValueError("with-body failed")

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.error_info["exception_type"] == "ValueError"
    assert trace_tree.error_info["message"] == "with-body failed"
    assert trace_tree.spans[0].error_info["exception_type"] == "ValueError"


@pytest.mark.asyncio
async def test_track__async_generator_used_as_context_manager__body_raises__error_propagated_and_recorded_on_span(
    fake_backend,
):
    # The async half: `contextlib.asynccontextmanager` uses `athrow()`.
    cleaned_up = []

    @contextlib.asynccontextmanager
    @tracker.track
    async def f(x):
        try:
            yield "yielded-1"
        finally:
            cleaned_up.append("closed")

    with pytest.raises(ValueError, match="with-body failed"):
        async with f("generator-input"):
            raise ValueError("with-body failed")

    assert cleaned_up == ["closed"]

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.error_info["exception_type"] == "ValueError"
    assert trace_tree.error_info["message"] == "with-body failed"
    assert trace_tree.spans[0].error_info["exception_type"] == "ValueError"


def test_track__generator_used_as_context_manager__generator_handles_body_error__error_suppressed_and_span_succeeds(
    fake_backend,
):
    # A context manager that handles the error suppresses it, as it would untracked.
    @contextlib.contextmanager
    @tracker.track
    def f(x):
        try:
            yield "yielded-1"
        except ValueError:
            pass

    with f("generator-input"):
        raise ValueError("with-body failed")

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_generator_trace("yielded-1"), fake_backend.trace_trees[0])


def test_track__generator_send__value_delivered_to_generator_and_yields_recorded(
    fake_backend,
):
    @tracker.track
    def f(x):
        received = yield "yielded-1"
        yield f" {received}"

    generator = f("generator-input")
    assert next(generator) == "yielded-1"
    assert generator.send("yielded-2") == " yielded-2"
    with pytest.raises(StopIteration):
        next(generator)

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace("yielded-1 yielded-2"), fake_backend.trace_trees[0]
    )


@pytest.mark.asyncio
async def test_track__async_generator_asend__value_delivered_to_generator_and_yields_recorded(
    fake_backend,
):
    @tracker.track
    async def f(x):
        received = yield "yielded-1"
        yield f" {received}"

    generator = f("generator-input")
    assert await generator.__anext__() == "yielded-1"
    assert await generator.asend("yielded-2") == " yielded-2"
    with pytest.raises(StopAsyncIteration):
        await generator.__anext__()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        _expected_generator_trace("yielded-1 yielded-2"), fake_backend.trace_trees[0]
    )


def test_track__slots_dataclass_input_and_output__encoded_as_dicts(fake_backend):
    @dataclasses.dataclass(slots=True)
    class Point:
        x: int
        y: int

    @tracker.track
    def f(p):
        return Point(x=p.x + 2, y=p.y + 2)

    f(Point(x=1, y=2))
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"p": {"x": 1, "y": 2}},
        output={"output": {"x": 3, "y": 4}},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"p": {"x": 1, "y": 2}},
                output={"output": {"x": 3, "y": 4}},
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


def test_track__trace_with_int_thread_id__thread_id_sent_as_string(fake_backend):
    @tracker.track
    def f(x, thread_id):
        opik_context.update_current_trace(thread_id=thread_id)
        return f"output-{x}"

    f("input-1", thread_id=42)
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "input-1", "thread_id": 42},
        output={"output": "output-input-1"},
        thread_id="42",
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "input-1", "thread_id": 42},
                output={"output": "output-input-1"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_with_non_string_tags__tags_sent_as_strings(fake_backend):
    @tracker.track
    def f(x):
        opik_context.update_current_span(tags=[1, None, "tag"])
        return f"output-{x}"

    f("input-1")
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={"x": "input-1"},
        output={"output": "output-input-1"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={"x": "input-1"},
                output={"output": "output-input-1"},
                tags=["1", "tag"],
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__span_with_invalid_model__only_that_span_is_dropped(fake_backend):
    @tracker.track
    def f_inner(x, model):
        opik_context.update_current_span(model=model)
        return f"inner-output-{x}"

    @tracker.track
    def f_outer():
        f_inner("input-1", model=123)
        f_inner("input-2", model="gpt-4o")
        return "outer-output"

    f_outer()
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={},
        output={"output": "outer-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={"x": "input-2", "model": "gpt-4o"},
                        output={"output": "inner-output-input-2"},
                        model="gpt-4o",
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                    )
                ],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


class _FailingAnonymizer(anonymizer.Anonymizer):
    def anonymize(self, data, **kwargs):
        if data == {"x": "unsafe"}:
            raise RuntimeError("anonymizer failed")
        return data


def test_track__anonymizer_raises_on_one_span__only_that_span_is_dropped(
    fake_backend,
):
    @tracker.track
    def f_inner(x):
        return f"inner-output-{x}"

    @tracker.track
    def f_outer():
        f_inner("unsafe")
        f_inner("safe")
        return "outer-output"

    opik.hooks.add_anonymizer(_FailingAnonymizer())
    try:
        f_outer()
        tracker.flush_tracker()
    finally:
        opik.hooks.clear_anonymizers()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f_outer",
        input={},
        output={"output": "outer-output"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f_outer",
                input={},
                output={"output": "outer-output"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="f_inner",
                        input={"x": "safe"},
                        output={"output": "inner-output-safe"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                    )
                ],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def _passthrough_async_wrapper(async_function):
    @functools.wraps(async_function)
    def wrapper(*args, **kwargs):
        return async_function(*args, **kwargs)

    return wrapper


def test_track__sync_runner_wrapping_async_function__returns_value_and_logs_trace(
    fake_backend,
):
    def run_synchronously(async_function):
        @functools.wraps(async_function)
        def wrapper(*args, **kwargs):
            return asyncio.run(async_function(*args, **kwargs))

        return wrapper

    @tracker.track
    def nested_sync_helper(x):
        return x * 2

    @tracker.track
    @run_synchronously
    async def fetch(x):
        return nested_sync_helper(x)

    assert fetch(21) == 42
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="fetch",
        input={"x": 21},
        output={"output": 42},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="fetch",
                input={"x": 21},
                output={"output": 42},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="nested_sync_helper",
                        input={"x": 21},
                        output={"output": 42},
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


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__isolates_gather_calls(
    fake_backend,
):
    @tracker.track
    async def child(x):
        return x * 2

    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        await asyncio.sleep(0)
        return await child(x)

    results = await asyncio.gather(fetch(1), fetch(2))
    assert results == [2, 4]
    assert opik_context.get_current_span_data() is None
    assert opik_context.get_current_trace_data() is None

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    traces_by_input = {t.input["x"]: t for t in fake_backend.trace_trees}
    assert set(traces_by_input.keys()) == {1, 2}

    for x_val, expected_out in [(1, 2), (2, 4)]:
        expected = TraceModel(
            id=ANY_BUT_NONE,
            name="fetch",
            input={"x": x_val},
            output={"output": expected_out},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="fetch",
                    input={"x": x_val},
                    output={"output": expected_out},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[
                        SpanModel(
                            id=ANY_BUT_NONE,
                            name="child",
                            input={"x": x_val},
                            output={"output": expected_out},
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
        assert_equal(expected, traces_by_input[x_val])


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__nested_under_parent(
    fake_backend,
):
    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        await asyncio.sleep(0)
        return x * 2

    @tracker.track
    async def outer():
        return await asyncio.gather(fetch(1), fetch(2))

    assert await outer() == [2, 4]
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    outer_span = fake_backend.trace_trees[0].spans[0]
    assert [s.input["x"] for s in outer_span.spans] == [1, 2]
    assert [s.output for s in outer_span.spans] == [{"output": 2}, {"output": 4}]


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__external_coro_preserves_outer_trace(
    fake_backend,
):
    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        await asyncio.sleep(0)
        return x * 2

    @tracker.track
    async def outer(coro):
        inner_res = await coro
        return f"outer-{inner_res}"

    detached_coro = fetch(5)
    assert await outer(detached_coro) == "outer-10"
    assert opik_context.get_current_span_data() is None
    assert opik_context.get_current_trace_data() is None

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    by_name = {t.name: t for t in fake_backend.trace_trees}
    assert by_name["fetch"].output == {"output": 10}
    assert by_name["outer"].output == {"output": "outer-10"}
    assert [s.name for s in by_name["outer"].spans] == ["outer"]


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__error_recorded_on_span(
    fake_backend,
):
    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        raise ValueError("boom")

    with pytest.raises(ValueError, match="boom"):
        await fetch(1)

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    root_span = fake_backend.trace_trees[0].spans[0]
    assert root_span.error_info is not None
    assert root_span.error_info["exception_type"] == "ValueError"
    assert root_span.error_info["message"] == "boom"


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__cancelled_mid_await_finalizes_trace(
    fake_backend,
):
    from opik.decorator import base_track_decorator

    entered = asyncio.Event()
    release = asyncio.Event()

    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        entered.set()
        await release.wait()
        return x

    before_trace_ids = set(base_track_decorator.TRACES_CREATED_BY_DECORATOR)
    task = asyncio.create_task(fetch(7))
    await entered.wait()
    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task

    assert opik_context.get_current_span_data() is None
    assert opik_context.get_current_trace_data() is None
    assert set(base_track_decorator.TRACES_CREATED_BY_DECORATOR) == before_trace_ids

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    root_span = fake_backend.trace_trees[0].spans[0]
    assert root_span.error_info is not None
    assert root_span.error_info["exception_type"] == "CancelledError"


@pytest.mark.asyncio
async def test_track__sync_passthrough_wrapper_over_async_function__closed_before_await_finalizes_trace(
    fake_backend,
):
    from opik.decorator import base_track_decorator

    @tracker.track
    @_passthrough_async_wrapper
    async def fetch(x):
        return x

    before_trace_ids = set(base_track_decorator.TRACES_CREATED_BY_DECORATOR)
    coro = fetch(9)
    coro.close()

    assert set(base_track_decorator.TRACES_CREATED_BY_DECORATOR) == before_trace_ids

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    root_span = fake_backend.trace_trees[0].spans[0]
    assert root_span.error_info is not None
    assert root_span.error_info["exception_type"] == "CancelledError"


@pytest.mark.asyncio
async def test_track__sync_function_returning_ensure_future__returns_task_without_cancelled_error(
    fake_backend,
):
    import gc

    async def inner(x):
        await asyncio.sleep(0)
        return x * 2

    @tracker.track
    def start_background_job(x):
        return asyncio.ensure_future(inner(x))

    done_event = asyncio.Event()
    callback_results = []
    task = start_background_job(21)

    assert isinstance(task, asyncio.Task)
    assert not task.done()
    task.add_done_callback(
        lambda done_task: (
            callback_results.append(done_task.result()),
            done_event.set(),
        )
    )
    await done_event.wait()
    assert task.done()
    assert callback_results == [42]

    # Fire-and-forget call: drop the returned Task without awaiting it and ensure
    # GC + loop ticks never log CancelledError on the tracked span.
    bg_done = asyncio.Event()
    bg_task = start_background_job(5)
    bg_task.add_done_callback(lambda _t: bg_done.set())
    del bg_task
    gc.collect()
    await bg_done.wait()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    for tree in fake_backend.trace_trees:
        root_span = tree.spans[0]
        assert root_span.name == "start_background_job"
        assert root_span.error_info is None


@pytest.mark.asyncio
async def test_track__sync_parent_over_tracked_sync_passthrough_async__records_awaited_result(
    fake_backend,
):
    async def impl(x):
        await asyncio.sleep(0)
        return f"done:{x}"

    @tracker.track
    def inner(x):
        return impl(x)

    @tracker.track
    def outer(x):
        return inner(x)

    result = await outer("hi")
    assert result == "done:hi"

    tracker.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="outer",
            input={"x": "hi"},
            output={"output": "done:hi"},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="outer",
                    input={"x": "hi"},
                    output={"output": "done:hi"},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[
                        SpanModel(
                            id=ANY_BUT_NONE,
                            name="inner",
                            input={"x": "hi"},
                            output={"output": "done:hi"},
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
        ),
        fake_backend.trace_trees[0],
    )
