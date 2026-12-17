"""Drive an async stream wrapper into each of the ways a stream can be dropped,
and record every ``finally_callback`` it makes.

``wrap`` is a ``wrap_async_stream``-shaped function. Two recorded calls for one
stream means its span was ingested twice.
"""

import asyncio
import gc
import time
from typing import Any, Callable, Dict, List

Calls = List[Dict[str, Any]]

TIMEOUT_SECONDS = 5.0
SETTLE_SECONDS = 0.1
POLL_INTERVAL_SECONDS = 0.005


def _recorder(calls: Calls) -> Callable[..., None]:
    def finally_callback(
        output,
        error_info,
        capture_output,
        generators_span_to_end,
        generators_trace_to_end,
    ):
        calls.append(
            {
                "output": output,
                "error_info": error_info,
                "capture_output": capture_output,
                "span": generators_span_to_end,
                "trace": generators_trace_to_end,
            }
        )

    return finally_callback


async def _source():
    for item in ("a", "b"):
        yield item


def _wrapped_source(wrap: Callable[..., Any], calls: Calls) -> Any:
    return wrap(
        _source(),
        "SPAN",
        None,
        lambda items: {"items": list(items)},
        _recorder(calls),
    )


def _timed_out() -> AssertionError:
    return AssertionError(f"no finalization within {TIMEOUT_SECONDS}s")


async def settled_finalizations(calls: Calls) -> Calls:
    """Wait for a finalization to land, then keep giving the loop turns.

    The asyncgen finalizer hook schedules ``aclose()`` on the loop, so how many
    turns the generator's own ``finally`` needs is up to the scheduler. Poll for
    the first call rather than sleeping a fixed number of times, then go on
    pumping the loop: a duplicate report would arrive on a later turn, and that
    is what these tests are checking for.
    """
    deadline = time.monotonic() + TIMEOUT_SECONDS
    while not calls:
        gc.collect()
        await asyncio.sleep(POLL_INTERVAL_SECONDS)
        if time.monotonic() > deadline:
            raise _timed_out()
    settle_until = time.monotonic() + SETTLE_SECONDS
    while time.monotonic() < settle_until:
        gc.collect()
        await asyncio.sleep(POLL_INTERVAL_SECONDS)
    return calls


def collect_finalizations(wrap: Callable[..., Any], advance: bool) -> Calls:
    """Drive an async stream through `wrap`, optionally advancing it, then drop it."""
    calls: Calls = []

    async def drive():
        generator = _wrapped_source(wrap, calls)
        if advance:
            await generator.__anext__()
        del generator
        return await settled_finalizations(calls)

    return asyncio.run(drive())


def finalizations_after_loop_closed(wrap: Callable[..., Any]) -> Calls:
    """Advance an async stream, then close the loop without shutdown_asyncgens().

    ``asyncio.run()`` always calls ``loop.shutdown_asyncgens()``, which gives
    the generator's ``finally`` a turn. A loop closed by hand does not, so the
    weakref finalizer is the only thing left that can end the span. With no loop
    left there is nothing to pump, so this polls ``gc.collect()`` alone.
    """
    calls: Calls = []
    holder = {}

    async def drive():
        generator = _wrapped_source(wrap, calls)
        await generator.__anext__()
        holder["generator"] = generator

    loop = asyncio.new_event_loop()
    try:
        loop.run_until_complete(drive())
    finally:
        loop.close()

    holder.clear()
    deadline = time.monotonic() + TIMEOUT_SECONDS
    while not calls:
        gc.collect()
        if time.monotonic() > deadline:
            raise _timed_out()
        time.sleep(POLL_INTERVAL_SECONDS)
    settle_until = time.monotonic() + SETTLE_SECONDS
    while time.monotonic() < settle_until:
        gc.collect()
        time.sleep(POLL_INTERVAL_SECONDS)
    return calls


def finalizations_through_reference_cycle(wrap: Callable[..., Any]) -> Calls:
    """Drop a half-read async stream into a reference cycle.

    The cycle collector frees it rather than refcounting, which is the path
    where the finalizer and the generator's own cleanup are most likely to
    disagree about what happened.
    """
    calls: Calls = []

    async def drive():
        generator = _wrapped_source(wrap, calls)
        await generator.__anext__()
        cycle = {}
        cycle["self"] = cycle
        cycle["generator"] = generator
        del generator, cycle
        return await settled_finalizations(calls)

    return asyncio.run(drive())
