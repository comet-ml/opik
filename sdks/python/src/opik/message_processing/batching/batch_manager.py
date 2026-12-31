import logging
import threading
from typing import Callable, Dict, Optional, Type
from .. import messages
from . import base_batcher
from . import flushing_thread

LOGGER = logging.getLogger(__name__)


class BatchManager:
    def __init__(
        self,
        message_to_batcher_mapping: Dict[
            Type[messages.BaseMessage], base_batcher.BaseBatcher
        ],
    ) -> None:
        self._message_to_batcher_mapping = message_to_batcher_mapping
        self._lock = threading.RLock()
        self._flushing_thread = flushing_thread.FlushingThread(
            flush_callable=lambda: self._flush_ready_callback(),
        )
        self._flush_ready_callback: Callable[[], None] = self.flush_ready

    def start(self, flush_ready_callback: Optional[Callable[[], None]] = None) -> None:
        """Start the background flushing thread.

        Args:
            flush_ready_callback: What the thread calls on every tick instead of
                ``flush_ready``. The streamer passes its own wrapper, so that
                periodic flushes run under the streamer's lock.
        """
        if flush_ready_callback is not None:
            self._flush_ready_callback = flush_ready_callback
        self._flushing_thread.start()

    def stop(self, flush: bool = True) -> None:
        """Stop the background flushing thread.

        Args:
            flush: If True (default), also flush any pending batches to the
                downstream queue before the thread exits — the historical
                behaviour. Set False to skip the final flush; pending batches
                are dropped. Only useful for fire-and-forget teardowns in
                tests that no longer care about pending data.
        """
        with self._lock:
            self._flushing_thread.close()
            if flush:
                self.flush()

    def message_supports_batching(self, message: messages.BaseMessage) -> bool:
        if message is None:
            return False

        if hasattr(message, "supports_batching"):
            return message.supports_batching

        return message.__class__ in self._message_to_batcher_mapping

    def process_message(self, message: messages.BaseMessage) -> None:
        with self._lock:
            self._message_to_batcher_mapping[type(message)].add(message)

    def is_empty(self) -> bool:
        with self._lock:
            return all(
                batcher.is_empty()
                for batcher in self._message_to_batcher_mapping.values()
            )

    def flush(self) -> None:
        """Flush every batcher, even if one of them fails.

        Like ``flush_ready``, a failure on one batcher must not skip
        the rest: their accumulated messages would otherwise stay
        queued past an explicit flush (or be lost on stop). Unlike
        ``flush_ready``, the first failure is re-raised after all
        batchers have been attempted so callers still see it.
        """
        with self._lock:
            first_exception = None
            for message_type, batcher in self._message_to_batcher_mapping.items():
                try:
                    batcher.flush()
                except Exception as exception:
                    LOGGER.warning(
                        "Batcher flush failed for message type %s (%s); "
                        "remaining batchers will still be flushed.",
                        getattr(message_type, "__name__", message_type),
                        type(exception).__name__,
                    )
                    if first_exception is None:
                        first_exception = exception
            if first_exception is not None:
                raise first_exception

    def flush_ready(self) -> None:
        """Flush every batcher whose flush interval has elapsed.

        Invoked periodically by ``FlushingThread``. Holds the lock for the
        whole iteration so adds and flushes serialize against each other.
        Each batcher's flush is wrapped in its own try/except so a failure
        on one batcher does not skip the rest in the same tick.
        """
        with self._lock:
            for batcher in self._message_to_batcher_mapping.values():
                try:
                    if batcher.is_ready_to_flush():
                        batcher.flush()
                except Exception:
                    LOGGER.exception(
                        "Batcher flush failed; remaining batchers will still be checked."
                    )
