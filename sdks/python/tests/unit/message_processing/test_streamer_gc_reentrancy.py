"""
Garbage collection can run a finalizer on any thread at any point, and ending a
span from a finalizer calls ``Streamer.put``. These tests fire that call while
the thread is inside the streamer's own critical sections.
"""

import datetime
import gc
import threading
from typing import Callable, Generator, List, Tuple
from unittest import mock

import pytest

from opik.message_processing import messages, streamer, streamer_constructors
from opik.message_processing.batching import base_batcher

THREAD_TIMEOUT_SECONDS = 5
FLUSH_TIMEOUT_SECONDS = 5


def _trace_message(trace_id: str) -> messages.CreateTraceMessage:
    return messages.CreateTraceMessage(
        trace_id=trace_id,
        project_name="test-project",
        name="test-trace",
        start_time=datetime.datetime(2024, 1, 1, 12, 0, 0),
        end_time=datetime.datetime(2024, 1, 1, 12, 0, 1),
        input=None,
        output=None,
        metadata=None,
        tags=None,
        error_info=None,
        thread_id=None,
        last_updated_at=None,
        source="sdk",
    )


class _DroppedStream:
    """Logs a trace when it is collected; only the garbage collector can free it."""

    def __init__(self, on_collected: Callable[[], None]) -> None:
        self._cycle = self
        self._on_collected = on_collected

    def __del__(self) -> None:
        self._on_collected()


class _Processor:
    def __init__(self) -> None:
        self.trace_ids: List[str] = []

    def process(self, message: messages.BaseMessage) -> None:
        if isinstance(message, messages.CreateTraceBatchMessage):
            self.trace_ids += [trace.id for trace in message.batch]


@pytest.fixture
def batching_streamer(
    fake_file_upload_manager, fake_replay_manager
) -> Generator[Tuple[streamer.Streamer, _Processor], None, None]:
    processor = _Processor()
    tested = streamer_constructors.construct_streamer(
        message_processor=processor,
        n_consumers=1,
        use_batching=True,
        use_attachment_extraction=False,
        file_uploader=fake_file_upload_manager,
        max_queue_size=None,
        fallback_replay_manager=fake_replay_manager,
    )
    gc_was_enabled = gc.isenabled()
    gc.disable()
    try:
        yield tested, processor
    finally:
        if gc_was_enabled:
            gc.enable()
        # In a thread: closing a deadlocked streamer would hang the whole run.
        _run_in_threads(lambda: tested.close(flush=False))


class _LockWithHook:
    """Runs ``after_acquire`` once, before the caller of ``acquire`` gets control back."""

    def __init__(self, lock, after_acquire: Callable[[], object]) -> None:
        self._lock = lock
        self._after_acquire = after_acquire
        self._fired = False

    def __getattr__(self, name: str) -> object:
        return getattr(self._lock, name)

    def acquire(self, *args, **kwargs) -> bool:
        acquired = self._lock.acquire(*args, **kwargs)
        if acquired and not self._fired:
            self._fired = True
            self._after_acquire()
        return acquired

    def __enter__(self) -> bool:
        return self.acquire()

    def __exit__(self, *args) -> None:
        self._lock.release()


def _run_in_threads(*targets: Callable[[], object]) -> bool:
    threads = [threading.Thread(target=target, daemon=True) for target in targets]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(THREAD_TIMEOUT_SECONDS)
    return not any(thread.is_alive() for thread in threads)


def test_put__gc_finalizer_during_flush_while_other_thread_puts__no_deadlock_and_nothing_lost(
    batching_streamer,
):
    tested, processor = batching_streamer
    flushing = threading.Event()
    collected = threading.Event()
    other_thread_inside_put = threading.Event()
    original_flush = base_batcher.BaseBatcher.flush
    original_preprocess = tested._batch_preprocessor.preprocess

    def flush(self: base_batcher.BaseBatcher) -> None:
        if not self.is_empty() and not collected.is_set():
            collected.set()
            flushing.set()
            other_thread_inside_put.wait(0.5)
            gc.collect()
        original_flush(self)

    def preprocess(message: messages.BaseMessage):
        if message.trace_id == "other-thread":
            other_thread_inside_put.set()
        return original_preprocess(message)

    def put_from_other_thread() -> None:
        flushing.wait(THREAD_TIMEOUT_SECONDS)
        tested.put(_trace_message("other-thread"))

    tested.put(_trace_message("main"))
    _DroppedStream(lambda: tested.put(_trace_message("finalizer")))

    with (
        mock.patch.object(base_batcher.BaseBatcher, "flush", flush),
        mock.patch.object(tested._batch_preprocessor, "preprocess", preprocess),
    ):
        finished = _run_in_threads(
            lambda: tested.flush(FLUSH_TIMEOUT_SECONDS), put_from_other_thread
        )

    assert finished, "ending a span from a GC finalizer deadlocked the streamer"
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)
    assert sorted(processor.trace_ids) == ["finalizer", "main", "other-thread"]


def test_put__gc_finalizer_while_batch_is_being_built__message_is_not_lost(
    batching_streamer,
):
    tested, processor = batching_streamer
    batcher = tested._batch_preprocessor._batch_manager._message_to_batcher_mapping[
        messages.CreateTraceMessage
    ]
    original_create_batches = batcher._create_batches_from_accumulated_messages

    def create_batches() -> List[messages.BaseMessage]:
        batches = original_create_batches()
        gc.collect()
        return batches

    tested.put(_trace_message("main"))
    _DroppedStream(lambda: tested.put(_trace_message("finalizer")))

    with mock.patch.object(
        batcher, "_create_batches_from_accumulated_messages", create_batches
    ):
        finished = _run_in_threads(lambda: tested.flush(FLUSH_TIMEOUT_SECONDS))

    assert finished
    assert sorted(processor.trace_ids) == ["finalizer", "main"]


def test_put__gc_finalizer_while_queue_lock_is_held__no_deadlock(batching_streamer):
    tested, processor = batching_streamer
    queue_lock_held = threading.Event()
    other_thread_started = threading.Event()

    def collect_with_queue_lock_held() -> None:
        # What a consumer thread does when a collection starts inside `get()`.
        with tested._message_queue._cond:
            queue_lock_held.set()
            other_thread_started.wait(THREAD_TIMEOUT_SECONDS)
            threading.Event().wait(0.3)
            gc.collect()

    def flush_from_other_thread() -> None:
        queue_lock_held.wait(THREAD_TIMEOUT_SECONDS)
        other_thread_started.set()
        tested.flush(FLUSH_TIMEOUT_SECONDS)

    tested.put(_trace_message("main"))
    _DroppedStream(lambda: tested.put(_trace_message("finalizer")))

    finished = _run_in_threads(collect_with_queue_lock_held, flush_from_other_thread)

    assert finished, "ending a span from a GC finalizer deadlocked the streamer"
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)
    assert sorted(processor.trace_ids) == ["finalizer", "main"]


def test_flush__gc_finalizer_flushes_on_lock_holding_thread__no_deadlock(
    batching_streamer,
):
    tested, processor = batching_streamer
    collected = threading.Event()
    original_flush = base_batcher.BaseBatcher.flush

    def flush(self: base_batcher.BaseBatcher) -> None:
        if not self.is_empty() and not collected.is_set():
            collected.set()
            gc.collect()
        original_flush(self)

    def end_span_and_flush() -> None:
        # What a finalizer in user code can do.
        tested.put(_trace_message("finalizer"))
        tested.flush(FLUSH_TIMEOUT_SECONDS)

    tested.put(_trace_message("main"))
    _DroppedStream(end_span_and_flush)

    with mock.patch.object(base_batcher.BaseBatcher, "flush", flush):
        finished = _run_in_threads(lambda: tested.flush(FLUSH_TIMEOUT_SECONDS))

    assert finished, "a flush from a GC finalizer deadlocked the streamer"
    assert collected.is_set()
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)
    assert sorted(processor.trace_ids) == ["finalizer", "main"]


@pytest.mark.parametrize("operation", ["put", "flush"])
def test_flush__gc_finalizer_flushes_right_after_lock_is_taken__no_deadlock(
    batching_streamer, operation
):
    tested, processor = batching_streamer
    run = {
        "put": lambda: tested.put(_trace_message("main")),
        "flush": lambda: tested.flush(FLUSH_TIMEOUT_SECONDS),
    }[operation]

    def end_span_and_flush() -> None:
        tested.put(_trace_message("finalizer"))
        tested.flush(FLUSH_TIMEOUT_SECONDS)

    # Its own flushes would fire the hook on the wrong thread.
    tested._batch_preprocessor._batch_manager._flushing_thread.close()
    tested._batch_preprocessor._batch_manager._flushing_thread.join()
    _DroppedStream(end_span_and_flush)

    with mock.patch.object(tested, "_lock", _LockWithHook(tested._lock, gc.collect)):
        finished = _run_in_threads(run)

    assert finished, "a flush from a GC finalizer deadlocked the streamer"
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)
    assert "finalizer" in processor.trace_ids


def test_close__called_on_lock_holding_thread__no_deadlock_and_nothing_lost(
    batching_streamer,
):
    """A SIGTERM handler that ends the client can interrupt a put."""
    tested, processor = batching_streamer
    original_preprocess = tested._batch_preprocessor.preprocess
    close_results: List[bool] = []

    def preprocess(message: messages.BaseMessage):
        close_results.append(tested.close(FLUSH_TIMEOUT_SECONDS))
        return original_preprocess(message)

    with mock.patch.object(tested._batch_preprocessor, "preprocess", preprocess):
        finished = _run_in_threads(lambda: tested.put(_trace_message("main")))

    assert finished, "closing from inside a put deadlocked the streamer"
    assert close_results == [False]
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)
    assert processor.trace_ids == ["main"]


def test_put__interrupted_right_after_lock_is_taken__lock_is_released(
    batching_streamer,
):
    tested, processor = batching_streamer
    tested._batch_preprocessor._batch_manager._flushing_thread.close()
    tested._batch_preprocessor._batch_manager._flushing_thread.join()

    lock = _LockWithHook(tested._lock, mock.Mock(side_effect=KeyboardInterrupt))
    with mock.patch.object(tested, "_lock", lock):
        with pytest.raises(KeyboardInterrupt):
            tested.put(_trace_message("main"))

    assert _run_in_threads(lambda: tested.flush(FLUSH_TIMEOUT_SECONDS))
    assert processor.trace_ids == ["main"]


def test_flush__message_reaches_queue_while_checking_if_all_done__not_reported_as_done(
    batching_streamer,
):
    tested, _ = batching_streamer
    tested._batch_preprocessor._batch_manager._flushing_thread.close()
    tested._batch_preprocessor._batch_manager._flushing_thread.join()
    delivery_allowed = threading.Event()
    tested._queue_consumers[0]._message_processor.process = (
        lambda message: delivery_allowed.wait(THREAD_TIMEOUT_SECONDS)
    )
    all_tasks_done = tested._message_queue.all_tasks_done

    def all_tasks_done_then_move_message_to_queue() -> bool:
        result = all_tasks_done()
        tested._flush_batches()
        return result

    tested._pending_messages.append(_trace_message("main"))
    try:
        with mock.patch.object(
            tested._message_queue,
            "all_tasks_done",
            all_tasks_done_then_move_message_to_queue,
        ):
            assert not tested._all_done()
    finally:
        delivery_allowed.set()


def test_put__many_threads__every_message_is_delivered_once_and_in_order(
    batching_streamer,
):
    tested, processor = batching_streamer

    def put_many(thread_index: int) -> Callable[[], None]:
        def run() -> None:
            for index in range(200):
                tested.put(_trace_message(f"{thread_index}-{index:03d}"))

        return run

    assert _run_in_threads(*[put_many(index) for index in range(8)])
    assert tested.flush(FLUSH_TIMEOUT_SECONDS)

    for thread_index in range(8):
        prefix = f"{thread_index}-"
        assert [t for t in processor.trace_ids if t.startswith(prefix)] == [
            f"{prefix}{index:03d}" for index in range(200)
        ]
