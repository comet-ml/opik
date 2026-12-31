import collections
import contextlib
import threading
import logging
import time
from typing import Deque, Iterator, List, Optional

from opik.file_upload import base_upload_manager
from . import data_loss, messages, message_queue, queue_consumer
from .. import _logging
from .. import synchronization
from .preprocessing import (
    attachments_preprocessor,
    batching_preprocessor,
)
from .replay import replay_manager


LOGGER = logging.getLogger(__name__)

# Long enough that a busy lock slows callers down instead of piling their messages
# on whichever thread holds it, short enough not to matter when a garbage
# collection finalizer is the one waiting.
PUT_LOCK_TIMEOUT_SECONDS = 0.05


class Streamer:
    """Moves messages from callers to the queue consumers.

    ``put`` can be called by a garbage collection finalizer, on any thread at any
    point, including on a thread that already holds one of the SDK's locks. So it
    never waits for ``_lock`` without a limit: it adds the message to
    ``_pending_messages``, and if the lock stays busy, its holder processes it.
    """

    def __init__(
        self,
        queue: message_queue.MessageQueue[messages.BaseMessage],
        queue_consumers: List[queue_consumer.QueueConsumer],
        attachments_preprocessor: attachments_preprocessor.AttachmentsPreprocessor,
        batch_preprocessor: batching_preprocessor.BatchingPreprocessor,
        file_uploader: base_upload_manager.BaseFileUploadManager,
        fallback_replay_manager: replay_manager.ReplayManager,
        data_loss_tracker: data_loss.DataLossTracker,
    ) -> None:
        # An RLock because it records its owner in the same step that takes it.
        # Nothing re-enters it on purpose: a call that interrupts the holder must
        # not change batches the holder is working on.
        self._lock = threading.RLock()
        self._pending_messages: Deque[messages.BaseMessage] = collections.deque()
        self._message_queue = queue
        self._queue_consumers = queue_consumers
        self._attachments_preprocessor = attachments_preprocessor
        self._batch_preprocessor = batch_preprocessor
        self._file_upload_manager = file_uploader
        self._fallback_replay_manager = fallback_replay_manager
        self._data_loss_tracker = data_loss_tracker

        self._drain = False

        self._message_queue.set_eviction_callback(self._on_message_evicted)

        self._start_queue_consumers()
        self._batch_preprocessor.start(flush_ready_callback=self._flush_ready_batches)

        self._fallback_replay_manager.set_replay_callback(self.put)
        self._fallback_replay_manager.start()

    @property
    def use_batching(self) -> bool:
        return self._batch_preprocessor._batch_manager is not None

    def put(self, message: messages.BaseMessage, force: bool = False) -> None:
        if self._drain and not force:
            return

        self._pending_messages.append(message)
        if not self._lock_held_by_current_thread():
            self._acquire_and_process_pending(PUT_LOCK_TIMEOUT_SECONDS)

    def _lock_held_by_current_thread(self) -> bool:
        # `_is_owned` is private, but there is no public way to ask, and
        # `threading.Condition` relies on the same method. An owner kept next to the
        # lock would be wrong for a moment after every acquire and release.
        return self._lock._is_owned()  # type: ignore[attr-defined]

    @contextlib.contextmanager
    def _locked(self) -> Iterator[None]:
        with self._lock:
            self._process_pending()
            yield
        self._acquire_and_process_pending(timeout=0)

    def _acquire_and_process_pending(self, timeout: float) -> None:
        # The check repeats after every release, so a message added while the lock
        # was held is never left behind.
        while self._pending_messages:
            # `acquire` is inside the `try`, so the lock is released even if a
            # KeyboardInterrupt lands right after it.
            try:
                if not self._lock.acquire(timeout=timeout):
                    return
                self._process_pending()
            finally:
                if self._lock_held_by_current_thread():
                    self._lock.release()

    def _process_pending(self) -> None:
        # Caller holds the lock. A message leaves the deque only after it has
        # reached a batch or the queue, so `_all_done` never misses it.
        while self._pending_messages:
            try:
                self._process_message(self._pending_messages[0])
            finally:
                self._pending_messages.popleft()

    def _process_message(self, message: messages.BaseMessage) -> None:
        try:
            # do embedded attachments pre-processing first (MUST ALWAYS BE DONE FIRST)
            preprocessed_message = self._attachments_preprocessor.preprocess(message)

            # do batching pre-processing third
            preprocessed_message = self._batch_preprocessor.preprocess(
                preprocessed_message
            )

            # work with resulting message if not fully consumed by preprocessors
            if preprocessed_message is not None:
                self._message_queue.put(preprocessed_message)
        except Exception as ex:
            LOGGER.error("Failed to process message by streamer: %s", ex, exc_info=ex)

    def _flush_batches(self) -> None:
        with self._locked():
            self._batch_preprocessor.flush()

    def _flush_ready_batches(self) -> None:
        with self._locked():
            self._batch_preprocessor.flush_ready()

    def close(self, timeout: Optional[int] = None, *, flush: bool = True) -> bool:
        """
        Stops data processing threads.

        Args:
            timeout: Budget for draining the pipeline. Only meaningful when
                ``flush`` is True; ignored otherwise.
            flush: If True (default), wait for queued messages and file uploads
                to reach the backend before closing — the historical
                production-safe behaviour. Set False for fire-and-forget
                teardowns where pending data can be dropped (e.g. per-test
                cleanup in e2e tests where assertions already polled the
                backend during the test body).

        Returns:
            Whether all data was flushed to the backend. Authoritative on a
            ``flush=True`` close: ``False`` if the internal ``flush(timeout)``
            timed out or messages were still parked for replay when the store was
            torn down; ``False`` on ``flush=False`` (pending data is deliberately
            dropped). Also ``False``, with nothing closed, when a finalizer or a
            signal handler calls it on a thread that is inside the streamer.
        """
        if self._lock_held_by_current_thread():
            # Same as in `flush`: the work left is this thread's own.
            LOGGER.debug("Streamer.close() called while this thread holds the lock")
            return False

        with self._locked():
            if self._drain:
                # Already closed — make the call idempotent so atexit can fire
                # safely after an explicit close (common in test teardown).
                return self._message_queue.empty()

        if flush:
            # Replay before anything is torn down. `flush()` is what actually
            # replays, and it can only do so while the replay manager (and the
            # SQLite store behind it) is alive and while this streamer is not yet
            # draining — `put()` drops everything once `_drain` is set. Tearing
            # either of those down first meant the messages parked by a temporary
            # server outage were deleted and then reported as a successful flush.
            flushed = self.flush(timeout)
            # Whatever is still parked dies with the store, so it is data loss.
            undelivered = self._record_undelivered_messages()

            # Only now stop accepting work and shut the machinery down.
            with self._locked():
                self._drain = True
            self._batch_preprocessor.stop(flush=False)
            self._fallback_replay_manager.close()
            # Wait for the replay thread, consumer queue, and file uploads to
            # actually drain before releasing the caller. Consumers must keep
            # running while the queue drains, so close them at the very end.
            self._fallback_replay_manager.join(timeout)
            self._close_queue_consumers()
            # An uncounted store (None) may have held messages, so not a success.
            self._close_secondary_processors(timeout, flush=False)
            return flushed and undelivered == 0
        else:
            with self._locked():
                self._drain = True
            self._batch_preprocessor.stop(flush=False)
            self._fallback_replay_manager.close()
            # Fire-and-forget: drop pending messages so the stop-signalled
            # consumers see an empty queue and exit on their own. No joins —
            # daemon threads can finish any in-flight HTTP request in the
            # background without blocking teardown.
            pending = self._message_queue.size()
            if pending > 0:
                LOGGER.warning(
                    "Streamer.close(flush=False) discarding %d queued message(s) "
                    "without flushing. Data that had not yet reached the backend "
                    "will be lost. Use flush=True (the default) if you need "
                    "durability — flush=False is intended for short-lived "
                    "tests/teardowns, not production shutdown.",
                    pending,
                )
            self._message_queue.clear()
            self._close_queue_consumers()
            self._close_secondary_processors(None, flush=False)
            return False

    def drain_to_processors(self, timeout: Optional[float] = None) -> bool:
        """Lightweight drain: ensure every message submitted so far has
        been applied to in-process chained processors (notably the
        `LocalEmulatorMessageProcessor`).

        Differs from `flush(...)` by skipping the file-upload manager
        and the fallback replay manager — both are concerned with
        backend delivery, not local processor state. Designed to be
        called frequently from the evaluation engine before invoking
        the agentic LLM judge, which reads the emulator's view of
        spans/error_info for the most-recently-run task. Without this
        drain, the queue consumer may still be processing the batch
        when scoring begins and the judge would see stale data.

        Returns True if everything drained within `timeout`; False
        if the timeout fired with messages still pending. The agentic
        path treats False as "best-effort applied" and proceeds with
        whatever state is currently in the emulator.
        """
        self._flush_batches()
        synchronization.wait_for_done(
            check_function=lambda: self._all_done(),
            timeout=timeout,
            sleep_time=0.05,
            progress_callback=self._flush_batches,
        )
        return self._all_done()

    def flush(self, timeout: Optional[float], upload_sleep_time: int = 5) -> bool:
        end_time = time.time() + timeout if timeout is not None else None

        if self._lock_held_by_current_thread():
            # Re-entered on the thread that holds the lock, by a finalizer or a
            # signal handler. The work left is this thread's own, so waiting for it
            # would never end; the outer holder finishes it.
            LOGGER.debug("Streamer.flush() called while this thread holds the lock")
            return False

        self._flush_batches()

        self._fallback_replay_manager.refresh_server_connection(
            None if end_time is None else max(0.0, end_time - time.time())
        )
        replayed = True
        if self._fallback_replay_manager.has_server_connection:
            # do replay only if we have a connection to the server
            replayed = self._fallback_replay_manager.flush(
                None if end_time is None else max(0.0, end_time - time.time())
            )

        synchronization.wait_for_done(
            check_function=lambda: self._all_done(),
            timeout=None if end_time is None else max(0.0, end_time - time.time()),
            sleep_time=0.1,
            progress_callback=self._flush_batches,
        )

        # flushing upload manager is blocking operation
        upload_flushed = self._file_upload_manager.flush(
            timeout=None if end_time is None else max(0.0, end_time - time.time()),
            sleep_time=upload_sleep_time,
        )

        processor_flushed = self._flush_secondary_processors(
            None if end_time is None else max(0.0, end_time - time.time())
        )
        flushed = upload_flushed and self._all_done() and replayed and processor_flushed
        LOGGER.debug(f"Streamer flushed completely: {flushed}")

        return flushed

    def _flush_secondary_processors(self, timeout: Optional[float]) -> bool:
        processor = getattr(self._queue_consumers[0], "_message_processor", None)
        flush = getattr(processor, "flush", None)
        return True if flush is None else bool(flush(timeout))

    def _close_secondary_processors(
        self, timeout: Optional[float], flush: bool
    ) -> None:
        processor = getattr(self._queue_consumers[0], "_message_processor", None)
        close = getattr(processor, "close", None)
        if close is not None:
            close(timeout, flush=flush)

    def _record_undelivered_messages(self) -> Optional[int]:
        """Returns the number of parked messages recorded as dropped, or None if
        they could not all be counted."""
        undelivered = 0
        counted = True
        try:
            for message in self._fallback_replay_manager.failed_messages():
                self._data_loss_tracker.record(
                    data_loss.FailedMessageInfo(
                        message_type=type(message).__name__,
                        reason=data_loss.FailureReason.UNDELIVERED_AT_SHUTDOWN,
                        item_count=message.item_count,
                    )
                )
                undelivered += 1
        except Exception as ex:
            counted = False
            LOGGER.error(
                "Failed to count messages left undelivered at shutdown: %s",
                ex,
                exc_info=ex,
            )

        if undelivered > 0:
            LOGGER.error(
                "%d message(s) could not be delivered because the Opik server was "
                "unreachable and were dropped at shutdown.",
                undelivered,
            )
        return undelivered if counted else None

    def _on_message_evicted(self, message: messages.BaseMessage) -> None:
        _logging.log_once_at_level(
            logging.ERROR,
            "The message queue size limit has been reached and messages are being "
            "discarded. Discarded messages are reported by Opik.get_errors_report().",
            logger=LOGGER,
        )
        self._data_loss_tracker.record(
            data_loss.FailedMessageInfo(
                message_type=type(message).__name__,
                reason=data_loss.FailureReason.QUEUE_OVERFLOW,
                item_count=message.item_count,
            )
        )

    def _all_done(self) -> bool:
        # `all_tasks_done()` is True only when every message accepted by
        # `put()` has been terminally handled by a consumer (its
        # `message_processor.process(...)` returned or raised a non-rate-limit
        # error). This closes the race where a message was popped off the
        # queue but not yet processed.
        # The checks go in the order a message moves, so a message that moves on
        # between two of them is seen by the later one.
        return (
            not self._pending_messages
            and self._batch_preprocessor.is_empty()
            and self._message_queue.all_tasks_done()
        )

    def __internal_api__failed_uploads__(self, timeout: Optional[float]) -> int:
        """Returns the number of failed file uploads. Blocking - waits for all uploads to complete."""
        return self._file_upload_manager.failed_uploads(timeout=timeout)

    def queue_size(self) -> int:
        return self._message_queue.size()

    def _start_queue_consumers(self) -> None:
        for consumer in self._queue_consumers:
            consumer.start()

    def _close_queue_consumers(self) -> None:
        for consumer in self._queue_consumers:
            consumer.close()
