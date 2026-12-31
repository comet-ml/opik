"""Sharing behaviour of Opik clients over ref-counted connection resources.

These assert only through the public client surface (`rest_client`, `trace()`,
`flush()`, `end()`): clients with a matching connection config reuse one
transport, distinct configs get their own, and ending one client does not
disable another that shares the connection. The ref-counting/eviction mechanics
themselves are covered at the manager level in
``test_connection_resource_manager.py``.
"""

import asyncio
import gc
import threading
import time
import weakref
from unittest import mock

import pytest

from opik.api_objects import opik_client
from opik.decorator import tracker


def _make_client(**kwargs) -> opik_client.Opik:
    return opik_client.Opik(_show_misconfiguration_message=False, **kwargs)


def test_get_global_client__concurrent_cold_start__creates_single_client():
    # Regression: get_global_client() must create the singleton once under
    # concurrency. When several threads hit the cold-start path together (e.g. a
    # tracer's _opik_client property accessed from parallel pipelines), each
    # building its own client would race the shared connection-resource manager
    # and, under a streamer-sharing test backend, close a streamer still in use —
    # hanging a later flush().
    opik_client.reset_global_client(end_client=False)

    thread_count = 8
    barrier = threading.Barrier(thread_count)
    constructed = []
    results = []
    results_lock = threading.Lock()

    def slow_construct(*args, **kwargs):
        time.sleep(0.02)  # widen the window a racy implementation would lose in
        client = object()
        constructed.append(client)
        return client

    def worker() -> None:
        barrier.wait()  # release all threads into the cold-start path together
        client = opik_client.get_global_client()
        with results_lock:
            results.append(client)

    try:
        with mock.patch.object(opik_client, "Opik", side_effect=slow_construct):
            threads = [threading.Thread(target=worker) for _ in range(thread_count)]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join()

        assert len(constructed) == 1  # built exactly once despite the race
        assert {id(client) for client in results} == {id(constructed[0])}
    finally:
        opik_client.reset_global_client(end_client=False)


def test_opik_clients__matching_connection_config__share_one_rest_client():
    client_a = _make_client()
    client_b = _make_client()
    try:
        # A shared connection is observable through the public REST client:
        # both handles expose the very same underlying client object.
        assert client_a.rest_client is client_b.rest_client
    finally:
        client_a.end(flush=False)
        client_b.end(flush=False)


def test_opik_clients__distinct_connection_config__use_separate_rest_clients():
    client_a = _make_client()
    client_b = _make_client(host="http://localhost:39999/api")
    try:
        assert client_a.rest_client is not client_b.rest_client
    finally:
        client_a.end(flush=False)
        client_b.end(flush=False)


def test_opik_client__logs_after_co_located_client_ended__data_still_delivered(
    fake_backend,
):
    keeper = _make_client()
    transient = _make_client()  # shares keeper's connection

    # Ending one client releases only its reference; the shared transport must
    # stay alive for the other handle.
    transient.end(flush=False)

    keeper.trace(name="after-sibling-end")
    keeper.flush()

    assert [trace.name for trace in fake_backend.trace_trees] == ["after-sibling-end"]

    keeper.end(flush=False)


def test_opik_client__dropped_without_end__is_garbage_collected(fake_backend):
    # No lingering strong reference (a cached manager entry, the GC finalizer, a
    # background thread, or the global singleton) should keep a dropped client
    # alive. After `del` + `gc.collect()`, its weakref must no longer resolve.
    # A unique host gives this handle its own isolated bundle so the assertion is
    # about this client alone.
    opik_client.reset_global_client(end_client=False)

    client = _make_client(host="http://localhost:39998/api")
    client_ref = weakref.ref(client)

    del client
    gc.collect()

    assert client_ref() is None


class _NoReentryWaitLock:
    """Wraps the global client lock so a wait that can never end fails fast.

    The worker thread already holds the lock while a garbage collection runs, so
    a wait that outlasts the timeout means the thread is waiting for itself.
    """

    def __init__(self, lock) -> None:
        self._lock = lock
        self.timed_out = False

    def acquire(self, blocking: bool = True, timeout: float = -1) -> bool:
        if blocking and timeout == -1:
            timeout = 5
        acquired = self._lock.acquire(blocking, timeout)
        if blocking and not acquired:
            self.timed_out = True
            raise RuntimeError("waited for the global client lock held by itself")
        return acquired

    def release(self) -> None:
        self._lock.release()

    def __enter__(self) -> "_NoReentryWaitLock":
        self.acquire()
        return self

    def __exit__(self, *exc_info) -> None:
        self.release()


def _start_sync_generator():
    @tracker.track
    def stream():
        yield "chunk-1"
        yield "chunk-2"

    generator = stream()
    assert next(generator) == "chunk-1"
    return generator


def _start_async_generator():
    @tracker.track
    async def stream():
        yield "chunk-1"
        yield "chunk-2"

    generator = stream()
    assert asyncio.run(generator.__anext__()) == "chunk-1"
    return generator


@pytest.mark.parametrize(
    "start_generator",
    [_start_sync_generator, _start_async_generator],
    ids=["sync", "async"],
)
def test_get_global_client__dropped_generator_collected_during_creation__one_client_and_span_kept(
    fake_backend, start_generator
):
    # A half-read tracked generator started under an earlier global client ends
    # its span when it is collected, and ending a span asks for the global client.
    # If that collection runs while get_global_client() is building the client,
    # the nested call happens on the thread that already holds the lock.
    generator = start_generator()
    opik_client.reset_global_client(end_client=False)
    cycle = [generator]
    cycle.append(cycle)  # only the cyclic collector can free it
    del generator, cycle

    real_opik = opik_client.Opik

    def opik_collecting_garbage_first(*args, **kwargs):
        gc.collect()
        return real_opik(*args, **kwargs)

    lock = _NoReentryWaitLock(opik_client._global_singleton_lock)
    results = []
    gc_was_enabled = gc.isenabled()
    gc.disable()
    try:
        with mock.patch.object(opik_client, "_global_singleton_lock", lock):
            with mock.patch.object(
                opik_client, "Opik", side_effect=opik_collecting_garbage_first
            ):
                worker = threading.Thread(
                    target=lambda: results.append(opik_client.get_global_client()),
                    daemon=True,
                )
                worker.start()
                worker.join(timeout=30)
    finally:
        if gc_was_enabled:
            gc.enable()

    assert not worker.is_alive()
    assert not lock.timed_out, "the nested call waited for its own lock"
    assert results == [opik_client.get_current_client_raw()]

    tracker.flush_tracker()
    assert [trace.output for trace in fake_backend.trace_trees] == [
        {"output": "chunk-1"}
    ]
