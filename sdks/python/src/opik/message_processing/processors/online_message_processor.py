import logging
import time
from typing import Any, Callable, Dict, List, Optional, Type

import httpx
import pydantic
import tenacity

from opik import dict_utils, exceptions, logging_messages
from opik.file_upload import base_upload_manager, types as upload_types
from opik.file_upload.s3_multipart_upload import s3_upload_error
from opik.rate_limit import rate_limit
from opik.rest_api import client as rest_api_client, core as rest_api_core
from opik.rest_client_configurator import retry_decorator
from opik.rest_api.types import (
    feedback_score_batch_item,
    feedback_score_batch_item_thread,
    guardrail,
    experiment_item,
    span_write,
    trace_write,
)

from . import assertion_results_processor, message_processors
from .. import data_loss, encoder_helpers, messages, payload_truncation, permissions
from ..replay import replay_manager, db_manager


LOGGER = logging.getLogger(__name__)


MessageProcessingHandler = Callable[[messages.BaseMessage], None]

# Unlike Opik's own RateLimit-Reset, a Retry-After-only 429 may come from a
# gateway enforcing a quota that lasts hours. Re-queueing forever would keep
# flush() and end() from ever returning, so messages are dropped once 429s have
# kept coming for this long.
_RETRY_AFTER_ONLY_GIVE_UP_SECONDS = 60.0
# Retries during a rate limit are at most MAX_RETRY_AFTER_SECONDS apart, so a
# longer gap means nothing was rate limited in between and a new window starts.
_RETRY_AFTER_ONLY_WINDOW_GAP_SECONDS = 2 * rate_limit.MAX_RETRY_AFTER_SECONDS


class OpikMessageProcessor(message_processors.BaseMessageProcessor):
    def __init__(
        self,
        rest_client: rest_api_client.OpikApi,
        file_upload_manager: base_upload_manager.BaseFileUploadManager,
        fallback_replay_manager: replay_manager.ReplayManager,
        unauthorized_message_types_registry: permissions.UnauthorizedMessageTypeRegistry,
        data_loss_tracker: data_loss.DataLossTracker,
        batch_memory_limit_mb: int = 50,
        max_payload_size_mb: Optional[float] = None,
        active: bool = True,
    ):
        self._rest_client = rest_client
        self._file_uploader = file_upload_manager
        self._batch_memory_limit_mb = batch_memory_limit_mb
        # Per-span size limit (MB). Oversized spans are truncated right before
        # sending. None disables the check.
        self._max_payload_size_mb = max_payload_size_mb
        self._is_active = active
        self._replay_manager = fallback_replay_manager
        self._unauthorized_message_types_registry = unauthorized_message_types_registry
        self._data_loss_tracker = data_loss_tracker
        self._retry_after_only_since: Optional[float] = None
        self._last_retry_after_only_429 = 0.0

        self._assertion_results_processor = (
            assertion_results_processor.AssertionResultsMessageProcessor(
                rest_client=rest_client,
            )
        )

        self._handlers: Dict[Type, MessageProcessingHandler] = {
            messages.CreateSpanMessage: self._process_create_span_message,  # type: ignore
            messages.CreateTraceMessage: self._process_create_trace_message,  # type: ignore
            messages.UpdateSpanMessage: self._process_update_span_message,  # type: ignore
            messages.UpdateTraceMessage: self._process_update_trace_message,  # type: ignore
            messages.AddTraceFeedbackScoresBatchMessage: self._process_add_trace_feedback_scores_batch_message,  # type: ignore
            messages.AddSpanFeedbackScoresBatchMessage: self._process_add_span_feedback_scores_batch_message,  # type: ignore
            messages.AddThreadsFeedbackScoresBatchMessage: self._process_add_threads_feedback_scores_batch_message,  # type: ignore
            messages.CreateSpansBatchMessage: self._process_create_spans_batch_message,  # type: ignore
            messages.CreateTraceBatchMessage: self._process_create_traces_batch_message,  # type: ignore
            messages.GuardrailBatchMessage: self._process_guardrail_batch_message,  # type: ignore
            messages.AddAssertionResultsBatchMessage: self._process_add_assertion_results_batch_message,  # type: ignore
            messages.CreateExperimentItemsBatchMessage: self._process_create_experiment_items_batch_message,  # type: ignore
            messages.CreateAttachmentMessage: self._process_create_attachment,  # type: ignore
            messages.AttachmentSupportingMessage: self._noop_handler,  # type: ignore
        }
        # list of messages to be ignored for replay because not used for communications with server
        # the AttachmentSupportingMessage is just marker container-message that later used to extract
        # the CreateAttachmentMessage and preprocessed original message
        self._ignored_message_types_for_replay = [messages.AttachmentSupportingMessage]

    def is_active(self) -> bool:
        return self._is_active

    def register_message_handler(
        self, message_type: Type, handler: MessageProcessingHandler
    ) -> None:
        """Registers a handler for a specific message type."""
        self._handlers[message_type] = handler

    def process(self, message: messages.BaseMessage) -> None:
        if not self.is_active():
            return

        # check if a message type is authorized to be processed
        if not self._unauthorized_message_types_registry.is_authorized(
            message.message_type
        ):
            LOGGER.debug(
                "Unauthorized message type: '%s' - ignored from processing.",
                message.message_type,
            )
            self._record_data_loss(
                message, data_loss.FailureReason.UNAUTHORIZED, status_code=401
            )
            return

        message_type = type(message)
        handler = self._handlers.get(message_type)
        if handler is None:
            LOGGER.debug("Unknown type of message - %s", message_type.__name__)
            return

        should_register_message = not self._should_ignore_replay_for_message_type(
            message
        )
        should_unregister_message = (
            self._replay_manager.has_server_connection and should_register_message
        )
        if isinstance(message, messages.CreateAttachmentMessage):
            # it would be unregistered by callback when the upload is finished
            should_unregister_message = False

        try:
            if isinstance(message, messages.AnonymizableMessage):
                # before the message is stored for replay, which keeps it on disk
                encoder_helpers.anonymize_message_in_place(message)

            if should_register_message:
                # handle replayable messages
                if self._replay_manager.has_server_connection:
                    # register a message with the replay manager and process it
                    self._replay_manager.register_message(message)

                    # A 429 that says when to retry is re-queued below, so the
                    # REST client must not also retry it on the consumer thread.
                    with retry_decorator.rate_limits_handled_by_caller():
                        handler(message)
                    # Attachments are only handed to the upload manager here,
                    # so they say nothing about whether the server accepts requests.
                    if not isinstance(message, messages.CreateAttachmentMessage):
                        self._retry_after_only_since = None
                else:
                    # register a message as failed and skip sending it to the backend
                    self._replay_manager.register_message(
                        message, status=db_manager.MessageStatus.failed
                    )
            else:
                # handle non-replayable messages (ignored types bypass replay entirely)
                handler(message)

        except rest_api_core.ApiError as exception:
            if exception.status_code == 409:
                # sometimes a retry mechanism works in a way that it sends the same request 2 times.
                # if the backend rejects the second request, we don't want users to see an error.
                if should_unregister_message:
                    self._replay_manager.unregister_message(message.message_id)  # type: ignore
                return
            elif exception.status_code == 429:
                headers = exception.headers or {}
                rate_limiter = rate_limit.parse_rate_limit(headers)
                if rate_limiter is not None:
                    raise exceptions.OpikCloudRequestsRateLimited(
                        headers=headers,
                        retry_after=rate_limiter.retry_after(),
                    )

                retry_after = rate_limit.parse_retry_after(headers)
                if retry_after is not None:
                    now = time.monotonic()
                    since = self._retry_after_only_since
                    if (
                        since is None
                        or now - self._last_retry_after_only_429
                        > _RETRY_AFTER_ONLY_WINDOW_GAP_SECONDS
                    ):
                        since = now
                        self._retry_after_only_since = since
                    self._last_retry_after_only_429 = now
                    if now - since < _RETRY_AFTER_ONLY_GIVE_UP_SECONDS:
                        raise exceptions.OpikCloudRequestsRateLimited(
                            headers=headers,
                            retry_after=retry_after,
                        )
                    LOGGER.error(
                        "Failed to process message: '%s' - rate limited (429) with "
                        "Retry-After for over %d seconds, the message is dropped.",
                        message_type.__name__,
                        _RETRY_AFTER_ONLY_GIVE_UP_SECONDS,
                    )
                else:
                    LOGGER.error(
                        "Failed to process message: '%s' - rate limited (429) without a "
                        "usable RateLimit-Reset or Retry-After header, the message is dropped.",
                        message_type.__name__,
                    )
                self._record_data_loss(
                    message,
                    data_loss.FailureReason.HTTP_CLIENT_ERROR,
                    status_code=429,
                    detail=str(exception),
                )
            elif exception.status_code == 401:
                LOGGER.error(
                    "Unauthorized message type '%s' processing request: %s",
                    message.message_type,
                    exception.body,
                )
                # register a message type as unauthorized to avoid re-sending it to the backend
                self._unauthorized_message_types_registry.add(message.message_type)
                self._record_data_loss(
                    message,
                    data_loss.FailureReason.UNAUTHORIZED,
                    status_code=401,
                    detail=str(exception.body),
                )
            else:
                error_tracking_extra = _generate_error_tracking_extra(
                    exception, message
                )
                LOGGER.error(
                    logging_messages.FAILED_TO_PROCESS_MESSAGE_IN_BACKGROUND_STREAMER,
                    message_type.__name__,
                    str(exception),
                    extra={"error_tracking_extra": error_tracking_extra},
                )
                self._record_data_loss(
                    message,
                    data_loss.FailureReason.from_status_code(exception.status_code),
                    status_code=exception.status_code,
                    detail=str(exception),
                )
        except tenacity.RetryError as retry_error:
            cause = retry_error.last_attempt.exception()
            error_tracking_extra = _generate_error_tracking_extra(cause, message)
            LOGGER.error(
                logging_messages.FAILED_TO_PROCESS_MESSAGE_IN_BACKGROUND_STREAMER,
                message_type.__name__,
                f"{cause.__class__.__name__} - {cause}",
                extra={"error_tracking_extra": error_tracking_extra},
            )
            LOGGER.warning(logging_messages.MAKE_SURE_OPIK_IS_CONFIGURED_CORRECTLY)
            self._record_data_loss(
                message,
                data_loss.FailureReason.from_status_code(
                    error_tracking_extra.get("status_code")
                ),
                status_code=error_tracking_extra.get("status_code"),
                detail=f"{cause.__class__.__name__} - {cause}",
            )
        except pydantic.ValidationError as validation_error:
            error_tracking_extra = _generate_error_tracking_extra(
                validation_error, message
            )
            LOGGER.error(
                "Failed to process message: '%s' due to input data validation error:\n%s\n",
                message_type.__name__,
                validation_error,
                exc_info=True,
                extra={"error_tracking_extra": error_tracking_extra},
            )
            self._record_data_loss(
                message,
                data_loss.FailureReason.SERIALIZATION,
                detail=str(validation_error),
            )
        except (httpx.ConnectError, httpx.TimeoutException) as ex:
            should_unregister_message = False
            LOGGER.warning(
                "Failed to process message: '%s' due to connection error. Will be retried later when connection is restored.",
                message_type.__name__,
            )
            if should_register_message and message.message_id is None:
                # failed before it was registered, e.g. in an anonymizer that calls
                # a service: keep it for replay, where it is anonymized again
                self._replay_manager.register_message(
                    message, status=db_manager.MessageStatus.failed
                )
            else:
                # mark a message as failed with replay manager due to a connection error
                self._replay_manager.message_sent_failed(
                    message.message_id,  # type: ignore
                    failure_reason=str(ex),
                )
        except Exception as exception:
            error_tracking_extra = _generate_error_tracking_extra(exception, message)
            LOGGER.error(
                logging_messages.FAILED_TO_PROCESS_MESSAGE_IN_BACKGROUND_STREAMER,
                message_type.__name__,
                str(exception),
                exc_info=True,
                extra={"error_tracking_extra": error_tracking_extra},
            )
            LOGGER.warning(logging_messages.MAKE_SURE_OPIK_IS_CONFIGURED_CORRECTLY)
            self._record_data_loss(
                message, data_loss.FailureReason.UNKNOWN, detail=str(exception)
            )

        # unregister a message from the reply manager because it is delivered or other error occurred
        if should_unregister_message:
            self._replay_manager.unregister_message(message.message_id)  # type: ignore

    def _record_data_loss(
        self,
        message: messages.BaseMessage,
        reason: data_loss.FailureReason,
        status_code: Optional[int] = None,
        detail: Optional[str] = None,
    ) -> None:
        self._data_loss_tracker.record(
            data_loss.FailedMessageInfo(
                message_type=type(message).__name__,
                reason=reason,
                item_count=message.item_count,
                status_code=status_code,
                detail=detail,
            )
        )

    def _process_create_span_message(
        self,
        message: messages.CreateSpanMessage,
    ) -> None:
        create_span_kwargs = message.as_payload_dict()
        cleaned_create_span_kwargs = dict_utils.remove_none_from_dict(
            create_span_kwargs
        )
        cleaned_create_span_kwargs = encoder_helpers.encode_and_anonymize(
            cleaned_create_span_kwargs,
            fields_to_anonymize=message.fields_to_anonymize(),
            encoded_fields=message.encoded_fields(),
            object_type="span",
        )

        # Enforce the per-object size limit right before sending, after attachment
        # extraction has already stripped/uploaded large attachments.
        if self._max_payload_size_mb is not None:
            payload_truncation.truncate_kwargs_if_needed(
                cleaned_create_span_kwargs, self._max_payload_size_mb, kind="span"
            )

        LOGGER.debug("Create span request: %s", cleaned_create_span_kwargs)
        self._rest_client.spans.create_span(**cleaned_create_span_kwargs)

    def _process_create_trace_message(
        self,
        message: messages.CreateTraceMessage,
    ) -> None:
        create_trace_kwargs = message.as_payload_dict()
        cleaned_create_trace_kwargs = dict_utils.remove_none_from_dict(
            create_trace_kwargs
        )
        cleaned_create_trace_kwargs = encoder_helpers.encode_and_anonymize(
            cleaned_create_trace_kwargs,
            fields_to_anonymize=message.fields_to_anonymize(),
            encoded_fields=message.encoded_fields(),
            object_type="trace",
        )

        # Same per-object size cap as spans: @track / manual trace logging mirror the
        # payload onto the trace, so an oversized trace input/output must be capped too.
        if self._max_payload_size_mb is not None:
            payload_truncation.truncate_kwargs_if_needed(
                cleaned_create_trace_kwargs, self._max_payload_size_mb, kind="trace"
            )

        LOGGER.debug("Create trace request: %s", cleaned_create_trace_kwargs)
        self._rest_client.traces.create_trace(**cleaned_create_trace_kwargs)

    def _process_update_span_message(
        self,
        message: messages.UpdateSpanMessage,
    ) -> None:
        update_span_kwargs = message.as_payload_dict()

        cleaned_update_span_kwargs = dict_utils.remove_none_from_dict(
            update_span_kwargs
        )
        cleaned_update_span_kwargs = encoder_helpers.encode_and_anonymize(
            cleaned_update_span_kwargs,
            fields_to_anonymize=message.fields_to_anonymize(),
            encoded_fields=message.encoded_fields(),
            object_type="span",
        )

        # Enforce the per-object size limit on updates too: an oversized
        # output/input attached via update_span (e.g. span.end(output=...)
        # once the create was already flushed) would otherwise bypass the cap.
        if self._max_payload_size_mb is not None:
            payload_truncation.truncate_kwargs_if_needed(
                cleaned_update_span_kwargs, self._max_payload_size_mb, kind="span"
            )

        LOGGER.debug("Update span request: %s", cleaned_update_span_kwargs)
        self._rest_client.spans.update_span(**cleaned_update_span_kwargs)

    def _process_update_trace_message(
        self,
        message: messages.UpdateTraceMessage,
    ) -> None:
        update_trace_kwargs = message.as_payload_dict()

        cleaned_update_trace_kwargs = dict_utils.remove_none_from_dict(
            update_trace_kwargs
        )
        cleaned_update_trace_kwargs = encoder_helpers.encode_and_anonymize(
            cleaned_update_trace_kwargs,
            fields_to_anonymize=message.fields_to_anonymize(),
            encoded_fields=message.encoded_fields(),
            object_type="trace",
        )

        # Cap oversized trace output/input attached via update (e.g. the @track
        # decorator setting the trace output when the root function returns).
        if self._max_payload_size_mb is not None:
            payload_truncation.truncate_kwargs_if_needed(
                cleaned_update_trace_kwargs, self._max_payload_size_mb, kind="trace"
            )

        LOGGER.debug("Update trace request: %s", cleaned_update_trace_kwargs)
        self._rest_client.traces.update_trace(**cleaned_update_trace_kwargs)
        LOGGER.debug("Sent trace %s", message.trace_id)

    def _process_add_span_feedback_scores_batch_message(
        self,
        message: messages.AddSpanFeedbackScoresBatchMessage,
    ) -> None:
        scores = [
            feedback_score_batch_item.FeedbackScoreBatchItem(
                **score_message.as_payload_dict()
            )
            for score_message in message.batch
        ]

        LOGGER.debug("Add spans feedbacks scores request of size: %d", len(scores))

        self._rest_client.spans.score_batch_of_spans(
            scores=scores,
        )
        LOGGER.debug("Sent batch of spans feedback scores %d", len(scores))

    def _process_add_trace_feedback_scores_batch_message(
        self,
        message: messages.AddTraceFeedbackScoresBatchMessage,
    ) -> None:
        scores = [
            feedback_score_batch_item.FeedbackScoreBatchItem(
                **score_message.as_payload_dict()
            )
            for score_message in message.batch
        ]

        LOGGER.debug("Add traces feedbacks scores request: %d", len(scores))

        self._rest_client.traces.score_batch_of_traces(
            scores=scores,
        )
        LOGGER.debug("Sent batch of traces feedbacks scores of size %d", len(scores))

    def _process_add_threads_feedback_scores_batch_message(
        self,
        message: messages.AddThreadsFeedbackScoresBatchMessage,
    ) -> None:
        scores = [
            feedback_score_batch_item_thread.FeedbackScoreBatchItemThread(
                **score_message.as_payload_dict()
            )
            for score_message in message.batch
        ]

        try:
            LOGGER.debug("Add threads feedbacks scores request of size %d", len(scores))
            self._rest_client.traces.score_batch_of_threads(
                scores=scores,
            )
            LOGGER.debug(
                "Sent batch of threads feedbacks scores of size %d", len(scores)
            )
        except rest_api_core.ApiError as exception:
            # In the case of AddThreadsFeedbackScoresBatchMessage, the backend will reject the request
            # if thread is not closed which can happen if the user is unaware of this fact.
            # Thus, we display the warning message.
            if exception.status_code == 409:
                LOGGER.warning(
                    "Threads feedbacks scores batch was rejected by the backend, reason: '%s'",
                    exception.body,
                )
            # propagate further to be handled in a unified error handler
            raise exception

    def _process_create_spans_batch_message(
        self, message: messages.CreateSpansBatchMessage
    ) -> None:
        LOGGER.debug("Create spans batch request of size %d", len(message.batch))
        # Enforce the per-object size limit right before sending, after attachment
        # extraction has already stripped/uploaded large attachments.
        batch: List[span_write.SpanWrite] = message.batch
        if self._max_payload_size_mb is not None:
            batch = payload_truncation.truncate_writes(
                batch, self._max_payload_size_mb, kind="span"
            )
        self._rest_client.spans.create_spans(spans=batch)
        LOGGER.debug("Sent spans batch of size %d", len(batch))

    def _process_create_traces_batch_message(
        self, message: messages.CreateTraceBatchMessage
    ) -> None:
        LOGGER.debug("Create trace batch request of size %d", len(message.batch))
        batch: List[trace_write.TraceWrite] = message.batch
        if self._max_payload_size_mb is not None:
            batch = payload_truncation.truncate_writes(
                batch, self._max_payload_size_mb, kind="trace"
            )
        self._rest_client.traces.create_traces(traces=batch)
        LOGGER.debug("Sent trace batch of size %d", len(batch))

    def _process_guardrail_batch_message(
        self,
        message: messages.GuardrailBatchMessage,
    ) -> None:
        batch = []

        for message_item in message.batch:
            guardrail_batch_item_message = guardrail.Guardrail(**message_item.__dict__)
            batch.append(guardrail_batch_item_message)

        self._rest_client.guardrails.create_guardrails(guardrails=batch)

    def _process_add_assertion_results_batch_message(
        self,
        message: messages.AddAssertionResultsBatchMessage,
    ) -> None:
        self._assertion_results_processor.process(message)

    def _process_create_experiment_items_batch_message(
        self,
        message: messages.CreateExperimentItemsBatchMessage,
    ) -> None:
        experiment_items_batch = [
            experiment_item.ExperimentItem(
                id=item.id,
                experiment_id=item.experiment_id,
                dataset_item_id=item.dataset_item_id,
                trace_id=item.trace_id,
                project_name=item.project_name,
                execution_policy=item.execution_policy,
            )
            for item in message.batch
        ]

        LOGGER.debug(
            "Create experiment items batch request of size %d",
            len(experiment_items_batch),
        )
        self._rest_client.experiments.create_experiment_items(
            experiment_items=experiment_items_batch
        )
        LOGGER.debug(
            "Sent experiment items batch of size %d", len(experiment_items_batch)
        )

    def _process_create_attachment(
        self, message: messages.CreateAttachmentMessage
    ) -> None:
        LOGGER.debug("Processing create attachment message")
        self._file_uploader.upload(
            message,
            on_upload_failed=self._on_upload_failed_callback(message.message_id),  # type: ignore
            on_upload_success=self._on_upload_success_callback(message.message_id),  # type: ignore
        )
        LOGGER.debug("Uploaded attachment with %s", message.file_name)

    def _on_upload_failed_callback(
        self, message_id: int
    ) -> upload_types.OnUploadFailureCallback:
        def _callback(error: Exception) -> None:
            if (
                isinstance(error, httpx.ConnectError)
                or isinstance(error, httpx.TimeoutException)
                or (
                    isinstance(error, s3_upload_error.S3UploadError)
                    and error.connection_error
                )
            ):
                self._replay_manager.message_sent_failed(
                    message_id, failure_reason=str(error)
                )
            else:
                # it is an unrecoverable error-unregister the message
                self._replay_manager.unregister_message(message_id)

        return _callback

    def _on_upload_success_callback(
        self, message_id: int
    ) -> upload_types.OnUploadSuccessCallback:
        def _callback() -> None:
            self._replay_manager.unregister_message(message_id)

        return _callback

    def _noop_handler(self, message: messages.BaseMessage) -> None:
        # just ignore the message
        pass

    def _should_ignore_replay_for_message_type(
        self, message: messages.BaseMessage
    ) -> bool:
        message_type = type(message)
        if message_type in self._ignored_message_types_for_replay:
            LOGGER.debug(
                "Message type %s is ignored list, replay management skipping for it.",
                message_type.__name__,
            )
            return True
        return False


def _generate_error_tracking_extra(
    exception: Exception, message: messages.BaseMessage
) -> Dict[str, Any]:
    result: Dict[str, Any] = {"exception": exception}

    if isinstance(exception, rest_api_core.ApiError):
        fingerprint = [
            type(message).__name__,
            type(exception).__name__,
            str(exception.status_code),
        ]
        result["fingerprint"] = fingerprint
        result["status_code"] = exception.status_code

    return result
