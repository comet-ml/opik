import asyncio
import functools
import gc
from typing import Any, AsyncGenerator, Callable, List, Optional

from opik import context_storage
from ...testlib import ANY_BUT_NONE, SpanModel, TraceModel


def _passthrough(func: Callable) -> Callable:
    """Wrap `func` with `functools.wraps`, hiding generator functions from inspection."""

    @functools.wraps(func)
    def wrapper(*args: Any, **kwargs: Any) -> Any:
        return func(*args, **kwargs)

    return wrapper


def _expected_generator_trace(
    output: Optional[str],
    name: str = "f",
    root_span: bool = True,
) -> TraceModel:
    """Expected trace of a generator named `name` called with `x="generator-input"`.

    `output` is the aggregated yielded text, or None when no output is logged. With
    `root_span=False` the trace has no duplicate root span
    (`create_duplicate_root_span=False`).
    """
    logged_output = None if output is None else {"output": output}
    spans = []
    if root_span:
        spans.append(
            SpanModel(
                id=ANY_BUT_NONE,
                name=name,
                input={"x": "generator-input"},
                output=logged_output,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        )
    return TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input={"x": "generator-input"},
        output=logged_output,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=spans,
        source="sdk",
    )


def _assert_ended_without_output(fake_backend: Any, root_span: bool = True) -> None:
    # The span/trace of a returned generator is started (and its start message sent)
    # when the call returns it, before it is known whether it will be iterated.
    # Dropping or closing it uniterated must still end that span/trace, so the start
    # does not stay open, but without an output: the generator body never ran.
    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.output is None
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is None
    if root_span:
        assert len(trace_tree.spans) == 1
        assert trace_tree.spans[0].output is None
        assert trace_tree.spans[0].end_time is not None
        assert trace_tree.spans[0].error_info is None
    else:
        assert trace_tree.spans == []
    assert context_storage.top_span_data() is None
    assert context_storage.get_trace_data() is None


async def _collect_async(generator: AsyncGenerator[str, None]) -> List[str]:
    return [value async for value in generator]


async def _drop_async_generator(generator: AsyncGenerator[str, None]) -> None:
    del generator
    gc.collect()
    for _ in range(10):
        await asyncio.sleep(0)
