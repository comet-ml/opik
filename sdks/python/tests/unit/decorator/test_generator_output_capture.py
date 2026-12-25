import gc
import weakref
from unittest import mock

import pytest

import opik
from opik import opik_context

from .generator_test_helpers import _passthrough


@pytest.mark.parametrize("capture_output", [True, False], ids=["capture", "no_capture"])
@pytest.mark.parametrize("wrapped", [False, True], ids=["direct", "returned"])
@pytest.mark.parametrize("close_early", [False, True], ids=["exhausted", "closed"])
def test_track__generator_output_capture__sync(
    fake_backend, capture_output, wrapped, close_early
):
    class Chunk:
        pass

    aggregator = mock.Mock(return_value="tokens")

    def stream():
        yield Chunk()
        yield Chunk()
        yield Chunk()

    tracked_stream = opik.track(
        capture_output=capture_output, generations_aggregator=aggregator
    )(_passthrough(stream) if wrapped else stream)
    generator = tracked_stream()
    first = weakref.ref(next(generator))
    next(generator)
    gc.collect()
    released = first() is None
    if close_early:
        generator.close()
    else:
        list(generator)

    opik.flush_tracker()
    (trace,) = fake_backend.trace_trees
    (span,) = trace.spans
    assert trace.end_time is not None and span.end_time is not None
    expected_output = {"output": "tokens"} if capture_output else None
    assert trace.output == span.output == expected_output
    assert released == (not capture_output)
    if capture_output:
        aggregator.assert_called_once()
        assert len(aggregator.call_args.args[0]) == (2 if close_early else 3)
    else:
        aggregator.assert_not_called()


@pytest.mark.asyncio
@pytest.mark.parametrize("capture_output", [True, False], ids=["capture", "no_capture"])
@pytest.mark.parametrize("wrapped", [False, True], ids=["direct", "returned"])
@pytest.mark.parametrize("close_early", [False, True], ids=["exhausted", "closed"])
async def test_track__generator_output_capture__async(
    fake_backend, capture_output, wrapped, close_early
):
    class Chunk:
        pass

    aggregator = mock.Mock(return_value="tokens")

    async def stream():
        yield Chunk()
        yield Chunk()
        yield Chunk()

    tracked_stream = opik.track(
        capture_output=capture_output, generations_aggregator=aggregator
    )(_passthrough(stream) if wrapped else stream)
    generator = tracked_stream()
    first = weakref.ref(await anext(generator))
    await anext(generator)
    gc.collect()
    released = first() is None
    if close_early:
        await generator.aclose()
    else:
        async for _ in generator:
            pass

    opik.flush_tracker()
    (trace,) = fake_backend.trace_trees
    (span,) = trace.spans
    assert trace.end_time is not None and span.end_time is not None
    expected_output = {"output": "tokens"} if capture_output else None
    assert trace.output == span.output == expected_output
    assert released == (not capture_output)
    if capture_output:
        aggregator.assert_called_once()
        assert len(aggregator.call_args.args[0]) == (2 if close_early else 3)
    else:
        aggregator.assert_not_called()


@pytest.mark.parametrize("wrapped", [False, True], ids=["direct", "returned"])
def test_track__generator_output_capture_disabled__explicit_outputs_preserved(
    fake_backend, wrapped
):
    def stream():
        opik_context.update_current_span(output={"summary": "span"})
        opik_context.update_current_trace(output={"summary": "trace"})
        yield "token"

    tracked_stream = opik.track(capture_output=False)(
        _passthrough(stream) if wrapped else stream
    )
    assert list(tracked_stream()) == ["token"]
    opik.flush_tracker()

    (trace,) = fake_backend.trace_trees
    (span,) = trace.spans
    assert trace.output == {"summary": "trace"}
    assert span.output == {"summary": "span"}
    assert trace.end_time is not None and span.end_time is not None
