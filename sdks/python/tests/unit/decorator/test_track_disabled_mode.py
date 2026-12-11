import asyncio

import pytest

from opik import opik_context
from opik.decorator import tracker

from ...testlib import patch_environ


def test_track_disabled_mode__nothing_logged__happyflow(fake_backend):
    tracker_instance = tracker.OpikTrackDecorator()

    with patch_environ({"OPIK_TRACK_DISABLE": "true"}):

        @tracker_instance.track
        def f_inner():
            return 42

        @tracker_instance.track
        def f_outer():
            f_inner()

        f_outer()
        tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 0
    assert len(fake_backend.span_trees) == 0


def test_track_disabled_mode__get_current_span_and_trace_called__spans_and_trace_are_none__nothing_logged(
    fake_backend,
):
    """
    When tracing is disabled, ``get_current_span_data()`` and ``get_current_trace_data()``
    must return ``None``. This safeguards existing scripts from unexpected failures
    when tracing is turned off.
    """
    tracker_instance = tracker.OpikTrackDecorator()

    with patch_environ({"OPIK_TRACK_DISABLE": "true"}):

        @tracker_instance.track
        def f():
            assert opik_context.get_current_span_data() is None
            assert opik_context.get_current_trace_data() is None

        f()
        tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 0
    assert len(fake_backend.span_trees) == 0


def test_track_disabled_mode__update_current_span_and_trace_called__no_errors_raised__nothing_logged(
    fake_backend,
):
    tracker_instance = tracker.OpikTrackDecorator()

    with patch_environ({"OPIK_TRACK_DISABLE": "true"}):

        @tracker_instance.track
        def f():
            opik_context.update_current_span(name="some-name")
            opik_context.update_current_trace(name="some-name")

        f()
        tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 0
    assert len(fake_backend.span_trees) == 0


@pytest.mark.parametrize(
    "tracking_kwargs",
    [
        {"opik_args": {"trace": {"thread_id": "thread-1"}}},
        {"opik_args": {"span": {"tags": "not-a-list"}}},
        {"opik_args": {"trace": {"metadata": "not-a-dict"}}},
        {
            "opik_distributed_trace_headers": {
                "opik_trace_id": "some-trace-id",
                "opik_parent_span_id": "some-span-id",
            }
        },
    ],
)
def test_track_disabled_mode__tracking_kwargs_passed__function_called_without_them__nothing_logged(
    fake_backend, tracking_kwargs
):
    tracker_instance = tracker.OpikTrackDecorator()

    with patch_environ({"OPIK_TRACK_DISABLE": "true"}):

        @tracker_instance.track
        def f(x):
            return x

        @tracker_instance.track
        async def async_f(x):
            return x

        @tracker_instance.track
        def generator_f(x):
            yield x

        @tracker_instance.track
        async def async_generator_f(x):
            yield x

        async def consume_async_generator():
            return [item async for item in async_generator_f(42, **tracking_kwargs)]

        assert f(42, **tracking_kwargs) == 42
        assert asyncio.run(async_f(42, **tracking_kwargs)) == 42
        assert list(generator_f(42, **tracking_kwargs)) == [42]
        assert asyncio.run(consume_async_generator()) == [42]
        tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 0
    assert len(fake_backend.span_trees) == 0


@pytest.mark.parametrize(
    "opik_args_value",
    [
        {"trace": {"thread_id": "thread-1"}},
        {"span": {"tags": "not-a-list"}},
    ],
)
def test_track_disabled_mode__function_declares_opik_args__value_passed_unchanged__nothing_logged(
    fake_backend, opik_args_value
):
    tracker_instance = tracker.OpikTrackDecorator()

    with patch_environ({"OPIK_TRACK_DISABLE": "true"}):

        @tracker_instance.track
        def f(opik_args=None):
            return opik_args

        @tracker_instance.track
        async def async_f(opik_args=None):
            return opik_args

        @tracker_instance.track
        def generator_f(opik_args=None):
            yield opik_args

        @tracker_instance.track
        async def async_generator_f(opik_args=None):
            yield opik_args

        async def consume_async_generator():
            return [item async for item in async_generator_f(opik_args=opik_args_value)]

        (generator_item,) = generator_f(opik_args=opik_args_value)
        (async_generator_item,) = asyncio.run(consume_async_generator())

        assert f(opik_args=opik_args_value) is opik_args_value
        assert asyncio.run(async_f(opik_args=opik_args_value)) is opik_args_value
        assert generator_item is opik_args_value
        assert async_generator_item is opik_args_value
        tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 0
    assert len(fake_backend.span_trees) == 0
