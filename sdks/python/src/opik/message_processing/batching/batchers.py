import logging
from typing import Union, cast, List

from opik.rest_api.types import span_write, trace_write
import opik.dict_utils as dict_utils

from . import base_batcher, sequence_splitter
from .. import data_loss, messages, encoder_helpers

LOGGER = logging.getLogger(__name__)


def _to_span_write(item: messages.BaseMessage) -> span_write.SpanWrite:
    span_write_kwargs = item.as_payload_dict()
    cleaned_span_write_kwargs = dict_utils.remove_none_from_dict(span_write_kwargs)
    cleaned_span_write_kwargs = encoder_helpers.encode_and_anonymize(
        cleaned_span_write_kwargs,
        fields_to_anonymize=messages.CreateSpansBatchMessage.fields_to_anonymize(),
        object_type="span",
    )
    return span_write.SpanWrite(**cleaned_span_write_kwargs)


def _to_trace_write(item: messages.BaseMessage) -> trace_write.TraceWrite:
    trace_write_kwargs = item.as_payload_dict()
    cleaned_trace_write_kwargs = dict_utils.remove_none_from_dict(trace_write_kwargs)
    cleaned_trace_write_kwargs = encoder_helpers.encode_and_anonymize(
        cleaned_trace_write_kwargs,
        fields_to_anonymize=messages.CreateTraceBatchMessage.fields_to_anonymize(),
        object_type="trace",
    )
    return trace_write.TraceWrite(**cleaned_trace_write_kwargs)


class _DroppingItemsBatcher(base_batcher.BaseBatcher):
    def _drop_item(self, item: messages.BaseMessage, exception: Exception) -> None:
        LOGGER.error(
            "Failed to process message: '%s' due to input data error:\n%s\n",
            type(item).__name__,
            exception,
            exc_info=True,
        )
        self._record_dropped_message(
            item, data_loss.FailureReason.SERIALIZATION, exception
        )


class CreateSpanMessageBatcher(_DroppingItemsBatcher):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.CreateSpansBatchMessage]:
        rest_spans: List[span_write.SpanWrite] = []

        for item in self._accumulated_messages:
            try:
                rest_spans.append(_to_span_write(item))
            except Exception as exception:
                self._drop_item(item, exception)

        memory_limited_batches = sequence_splitter.split_into_batches(
            items=rest_spans,
            max_payload_size_MB=self._batch_memory_limit_mb,
        )

        batches = []
        for batch in memory_limited_batches:
            batches.append(messages.CreateSpansBatchMessage(batch=batch))

        return batches

    def add(self, message: messages.CreateSpanMessage) -> None:  # type: ignore
        # remove any duplicate start span message from the batch that was already added
        if message.end_time is not None:
            self._remove_matching_messages(lambda x: x.span_id == message.span_id)  # type: ignore

        return super().add(message)


class CreateTraceMessageBatcher(_DroppingItemsBatcher):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.CreateTraceBatchMessage]:
        rest_traces: List[trace_write.TraceWrite] = []

        for item in self._accumulated_messages:
            try:
                rest_traces.append(_to_trace_write(item))
            except Exception as exception:
                self._drop_item(item, exception)

        memory_limited_batches = sequence_splitter.split_into_batches(
            items=rest_traces,
            max_payload_size_MB=self._batch_memory_limit_mb,
        )

        batches = []
        for batch in memory_limited_batches:
            batches.append(messages.CreateTraceBatchMessage(batch=batch))

        return batches

    def add(self, message: messages.CreateTraceMessage) -> None:  # type: ignore
        # remove any duplicate start trace message from the batch that was already added
        if message.end_time is not None:
            self._remove_matching_messages(lambda x: x.trace_id == message.trace_id)  # type: ignore

        return super().add(message)


class BaseAddFeedbackScoresBatchMessageBatcher(base_batcher.BaseBatcher):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[
        Union[
            messages.AddSpanFeedbackScoresBatchMessage,
            messages.AddTraceFeedbackScoresBatchMessage,
            messages.AddThreadsFeedbackScoresBatchMessage,
        ]
    ]:
        return super()._create_batches_from_accumulated_messages()  # type: ignore

    def _split_accumulated_messages_by_payload_size(
        self,
    ) -> List[List[messages.BaseMessage]]:
        return sequence_splitter.split_into_batches(
            self._accumulated_messages,
            max_payload_size_MB=self._batch_memory_limit_mb,
        )

    def add(  # type: ignore
        self,
        message: Union[
            messages.AddSpanFeedbackScoresBatchMessage,
            messages.AddTraceFeedbackScoresBatchMessage,
            messages.AddThreadsFeedbackScoresBatchMessage,
        ],
    ) -> None:
        new_messages = message.batch
        n_new_messages = len(new_messages)
        n_accumulated_messages = len(self._accumulated_messages)

        if n_new_messages + n_accumulated_messages >= self._max_batch_size:
            free_space_in_accumulator = self._max_batch_size - n_accumulated_messages

            messages_that_fit_in_batch = new_messages[:free_space_in_accumulator]
            messages_that_dont_fit_in_batch = new_messages[free_space_in_accumulator:]

            self._accumulated_messages += messages_that_fit_in_batch
            new_messages = messages_that_dont_fit_in_batch
            self.flush()

        self._accumulated_messages += new_messages


class AddSpanFeedbackScoresBatchMessageBatcher(
    BaseAddFeedbackScoresBatchMessageBatcher
):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.AddSpanFeedbackScoresBatchMessage]:
        return [
            messages.AddSpanFeedbackScoresBatchMessage(
                batch=batch,  # type: ignore
                supports_batching=False,
            )
            for batch in self._split_accumulated_messages_by_payload_size()
        ]


class AddTraceFeedbackScoresBatchMessageBatcher(
    BaseAddFeedbackScoresBatchMessageBatcher
):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.AddTraceFeedbackScoresBatchMessage]:
        return [
            messages.AddTraceFeedbackScoresBatchMessage(
                batch=batch,  # type: ignore
                supports_batching=False,
            )
            for batch in self._split_accumulated_messages_by_payload_size()
        ]


class AddThreadsFeedbackScoresBatchMessageBatcher(
    BaseAddFeedbackScoresBatchMessageBatcher
):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.AddThreadsFeedbackScoresBatchMessage]:
        return [
            messages.AddThreadsFeedbackScoresBatchMessage(
                batch=batch,  # type: ignore
                supports_batching=False,
            )
            for batch in self._split_accumulated_messages_by_payload_size()
        ]


class GuardrailBatchMessageBatcher(base_batcher.BaseBatcher):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.GuardrailBatchMessage]:
        batch = []

        for batch_message in self._accumulated_messages:
            batch_of_message_item = cast(
                messages.GuardrailBatchMessage, batch_message
            ).batch
            batch.extend(batch_of_message_item)

        return [messages.GuardrailBatchMessage(batch=batch, supports_batching=False)]  # type: ignore

    def add(self, message: messages.GuardrailBatchMessage) -> None:  # type: ignore
        return super().add(message)


class CreateExperimentItemsBatchMessageBatcher(base_batcher.BaseBatcher):
    def _create_batches_from_accumulated_messages(  # type: ignore
        self,
    ) -> List[messages.CreateExperimentItemsBatchMessage]:
        return [
            messages.CreateExperimentItemsBatchMessage(
                batch=self._accumulated_messages,  # type: ignore
                supports_batching=False,
            )
        ]

    def add(  # type: ignore
        self, message: messages.CreateExperimentItemsBatchMessage
    ) -> None:
        new_messages = message.batch
        n_new_messages = len(new_messages)
        n_accumulated_messages = len(self._accumulated_messages)

        if n_new_messages + n_accumulated_messages >= self._max_batch_size:
            free_space_in_accumulator = self._max_batch_size - n_accumulated_messages

            messages_that_fit_in_batch = new_messages[:free_space_in_accumulator]
            messages_that_dont_fit_in_batch = new_messages[free_space_in_accumulator:]

            self._accumulated_messages += messages_that_fit_in_batch
            new_messages = messages_that_dont_fit_in_batch
            self.flush()

        self._accumulated_messages += new_messages
