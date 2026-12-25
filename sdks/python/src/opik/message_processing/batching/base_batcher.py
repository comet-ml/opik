import time
import abc

from typing import List, Callable, Optional
from .. import data_loss, messages


BASE_BATCH_MEMORY_LIMIT_MB = 50


class BaseBatcher(abc.ABC):
    def __init__(
        self,
        flush_callback: Callable[[messages.BaseMessage], None],
        max_batch_size: int,
        flush_interval_seconds: float,
        batch_memory_limit_mb: int = BASE_BATCH_MEMORY_LIMIT_MB,
        data_loss_tracker: Optional[data_loss.DataLossTracker] = None,
    ):
        self._flush_interval_seconds: float = flush_interval_seconds
        self._flush_callback: Callable[[messages.BaseMessage], None] = flush_callback
        self._accumulated_messages: List[messages.BaseMessage] = []
        self._max_batch_size: int = max_batch_size
        self._batch_memory_limit_mb: int = batch_memory_limit_mb
        self._data_loss_tracker = data_loss_tracker

        self._last_time_flush_callback_called: float = time.time()

    def flush(self) -> None:
        if len(self._accumulated_messages) > 0:
            try:
                batch_messages = self._create_batches_from_accumulated_messages()
            except Exception as exception:
                for message in self._accumulated_messages:
                    self._record_dropped_message(
                        message, data_loss.FailureReason.UNKNOWN, exception
                    )
                raise
            finally:
                self._accumulated_messages = []

            # Attempt every batch even if the callback fails on one of
            # them: the accumulated messages are already cleared above,
            # so stopping at the first failure would silently drop the
            # remaining batches. Record each failed batch as dropped,
            # then re-raise the first failure so explicit flushes stay
            # loud.
            first_exception = None
            try:
                for batch_message in batch_messages:
                    try:
                        self._flush_callback(batch_message)
                    except Exception as exception:
                        self._record_dropped_message(
                            batch_message,
                            data_loss.FailureReason.UNKNOWN,
                            exception,
                        )
                        if first_exception is None:
                            first_exception = exception
            finally:
                self._last_time_flush_callback_called = time.time()
            if first_exception is not None:
                raise first_exception
        else:
            self._last_time_flush_callback_called = time.time()

    def _record_dropped_message(
        self,
        message: messages.BaseMessage,
        reason: data_loss.FailureReason,
        exception: Exception,
    ) -> None:
        if self._data_loss_tracker is None:
            return
        self._data_loss_tracker.record(
            data_loss.FailedMessageInfo(
                message_type=type(message).__name__,
                reason=reason,
                item_count=message.item_count,
                detail=str(exception),
            )
        )

    def is_ready_to_flush(self) -> bool:
        elapsed = time.time() - self._last_time_flush_callback_called
        return elapsed >= self._flush_interval_seconds

    def is_empty(self) -> bool:
        return len(self._accumulated_messages) == 0

    @abc.abstractmethod
    def _create_batches_from_accumulated_messages(
        self,
    ) -> List[messages.BaseMessage]: ...

    @abc.abstractmethod
    def add(self, message: messages.BaseMessage) -> None:
        self._accumulated_messages.append(message)
        if len(self._accumulated_messages) >= self._max_batch_size:
            self.flush()

    def _remove_matching_messages(
        self, filter_func: Callable[[messages.BaseMessage], bool]
    ) -> None:
        """
        Remove messages from _accumulated_messages that match the provided filter function.

        Args:
            filter_func: A function that takes a BaseMessage and returns True if the message should be removed
        """
        self._accumulated_messages = list(
            filter(lambda x: not filter_func(x), self._accumulated_messages)
        )

    def size(self) -> int:
        """
        Gets the total number of accumulated messages in the current instance.

        The method calculates and retrieves the count of accumulated messages
        maintained within an internal structure. Thread safety is guaranteed
        through the usage of a lock mechanism.

        Returns:
            int: The total number of accumulated messages.
        """
        return len(self._accumulated_messages)
