import asyncio
from unittest import mock

import pytest

from opik.decorator import span_creation_handler, tracker
from ...testlib import ANY_BUT_NONE, ANY_STRING, SpanModel, TraceModel, assert_equal


class _CustomBaseError(BaseException):
    pass


@pytest.mark.asyncio
async def test_track__async_generator_cancelled_mid_iteration__ends_span_with_error_info(
    fake_backend,
):
    ready_to_cancel = asyncio.Event()
    release = asyncio.Event()

    @tracker.track
    async def stream(x):
        yield "chunk-1"
        ready_to_cancel.set()
        await release.wait()
        yield "chunk-2"

    generator = stream("input-value")

    async def consume():
        first = await generator.__anext__()
        assert first == "chunk-1"
        await generator.__anext__()

    task = asyncio.create_task(consume())
    await ready_to_cancel.wait()
    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task

    try:
        # Span must already be finalized before aclose() or garbage collection.
        tracker.flush_tracker()

        expected_error_info = {
            "exception_type": "CancelledError",
            "message": None,
            "traceback": ANY_STRING,
        }
        expected_trace = TraceModel(
            id=ANY_BUT_NONE,
            name="stream",
            input={"x": "input-value"},
            output=None,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            error_info=expected_error_info,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="stream",
                    input={"x": "input-value"},
                    output=None,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    error_info=expected_error_info,
                    spans=[],
                    source="sdk",
                )
            ],
            source="sdk",
        )

        assert len(fake_backend.trace_trees) == 1
        assert_equal(expected_trace, fake_backend.trace_trees[0])
    finally:
        # Later cleanup must not overwrite error_info or emit a duplicate trace.
        await generator.aclose()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected_trace, fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_track__async_generator_cancelled_before_first_yield__ends_span_with_error_info(
    fake_backend,
):
    entered = asyncio.Event()
    release = asyncio.Event()

    @tracker.track
    async def stream(x):
        entered.set()
        await release.wait()
        yield "never"

    generator = stream("early-input")
    task = asyncio.create_task(generator.__anext__())
    await entered.wait()
    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task

    try:
        tracker.flush_tracker()

        assert len(fake_backend.trace_trees) == 1
        trace_tree = fake_backend.trace_trees[0]
        assert trace_tree.end_time is not None
        assert trace_tree.error_info is not None
        assert trace_tree.error_info["exception_type"] == "CancelledError"
        assert len(trace_tree.spans) == 1
        assert trace_tree.spans[0].end_time is not None
        assert trace_tree.spans[0].error_info is not None
        assert trace_tree.spans[0].error_info["exception_type"] == "CancelledError"
    finally:
        await generator.aclose()


@pytest.mark.asyncio
async def test_track__async_generator_cancelled_inside_parent_span__preserves_parent_context(
    fake_backend,
):
    entered = asyncio.Event()
    release = asyncio.Event()

    @tracker.track
    async def stream():
        entered.set()
        await release.wait()
        yield "chunk"

    @tracker.track
    async def parent():
        generator = stream()
        task = asyncio.create_task(generator.__anext__())
        await entered.wait()
        task.cancel()
        try:
            await task
        except asyncio.CancelledError:
            pass
        finally:
            await generator.aclose()
        return "recovered"

    @tracker.track
    def independent():
        return "after"

    assert await parent() == "recovered"
    assert independent() == "after"

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 2

    parent_trace = fake_backend.trace_trees[0]
    assert parent_trace.name == "parent"
    assert parent_trace.output == {"output": "recovered"}
    assert parent_trace.error_info is None
    assert len(parent_trace.spans) == 1

    parent_span = parent_trace.spans[0]
    assert parent_span.error_info is None
    assert len(parent_span.spans) == 1
    child_span = parent_span.spans[0]
    assert child_span.name == "stream"
    assert child_span.end_time is not None
    assert child_span.error_info is not None
    assert child_span.error_info["exception_type"] == "CancelledError"

    independent_trace = fake_backend.trace_trees[1]
    assert independent_trace.name == "independent"
    assert independent_trace.output == {"output": "after"}


@pytest.mark.asyncio
async def test_track__async_generator_catches_cancellation_and_yields_fallback__records_success(
    fake_backend,
):
    ready_to_cancel = asyncio.Event()
    release = asyncio.Event()

    @tracker.track
    async def stream():
        yield "chunk-1"
        try:
            ready_to_cancel.set()
            await release.wait()
        except asyncio.CancelledError:
            yield "fallback"

    generator = stream()

    async def consume():
        items = [await generator.__anext__()]
        items.append(await generator.__anext__())
        with pytest.raises(StopAsyncIteration):
            await generator.__anext__()
        return items

    task = asyncio.create_task(consume())
    await ready_to_cancel.wait()
    task.cancel()

    assert await task == ["chunk-1", "fallback"]

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.output == {"output": "chunk-1fallback"}
    assert trace_tree.error_info is None


def test_track__sync_generator_base_exception__ends_span_with_error_info(
    fake_backend,
):
    @tracker.track
    def stream(x):
        yield "first"
        raise _CustomBaseError("abort")

    generator = stream("sync-input")
    assert next(generator) == "first"

    with pytest.raises(_CustomBaseError, match="abort"):
        next(generator)

    try:
        tracker.flush_tracker()

        assert len(fake_backend.trace_trees) == 1
        trace_tree = fake_backend.trace_trees[0]
        assert trace_tree.end_time is not None
        assert trace_tree.error_info is not None
        assert trace_tree.error_info["exception_type"] == "_CustomBaseError"
        assert trace_tree.error_info["message"] == "abort"
        assert len(trace_tree.spans) == 1
        assert trace_tree.spans[0].error_info is not None
        assert trace_tree.spans[0].error_info["exception_type"] == "_CustomBaseError"
    finally:
        # Explicit close afterwards must not overwrite error_info or log a second trace.
        generator.close()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert trace_tree.error_info["exception_type"] == "_CustomBaseError"


@pytest.mark.asyncio
async def test_track__async_generator_error_before_span_created__does_not_corrupt_parent_context(
    fake_backend,
):
    @tracker.track
    async def inner():
        yield "value"

    @tracker.track
    async def parent():
        generator = inner()
        with mock.patch.object(
            span_creation_handler,
            "create_span_respecting_context",
            side_effect=RuntimeError("span init failed"),
        ):
            with pytest.raises(RuntimeError, match="span init failed"):
                await generator.__anext__()
        await generator.aclose()
        return "parent-ok"

    assert await parent() == "parent-ok"

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.name == "parent"
    assert trace_tree.output == {"output": "parent-ok"}
    assert trace_tree.error_info is None
    assert len(trace_tree.spans) == 1
    assert trace_tree.spans[0].spans == []


def test_track__generator_exception_with_broken_str__still_ends_span_and_preserves_original_error(
    fake_backend,
):
    class _BrokenStrBaseError(BaseException):
        def __str__(self) -> str:
            raise RuntimeError("str failed")

    @tracker.track
    def stream(x):
        yield "first"
        raise _BrokenStrBaseError()

    generator = stream("input-value")
    assert next(generator) == "first"

    with pytest.raises(_BrokenStrBaseError):
        next(generator)

    try:
        tracker.flush_tracker()

        assert len(fake_backend.trace_trees) == 1
        trace_tree = fake_backend.trace_trees[0]
        assert trace_tree.end_time is not None
        assert trace_tree.error_info is not None
        assert trace_tree.error_info["exception_type"] == "_BrokenStrBaseError"
        assert len(trace_tree.spans) == 1
        assert trace_tree.spans[0].end_time is not None
        assert trace_tree.spans[0].error_info is not None
        assert trace_tree.spans[0].error_info["exception_type"] == "_BrokenStrBaseError"
    finally:
        generator.close()

    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert trace_tree.error_info["exception_type"] == "_BrokenStrBaseError"
