import copy
import logging
import os
import random
import re
import string
from typing import Any, Dict, Optional, NamedTuple, List, Literal, Set, Tuple, cast

import opik.hooks
from opik import jsonable_encoder
from opik.api_objects.attachment import (
    attachments_extractor,
    attachment_context,
    converters,
)

from . import message_processors
from ..preprocessing import constants
from .. import encoder_helpers, messages, streamer


LOGGER = logging.getLogger(__name__)


class EntityDetails(NamedTuple):
    entity_type: Literal["span", "trace"]
    entity_id: str
    project_name: str


class AttachmentsExtractionProcessor(message_processors.BaseMessageProcessor):
    """
    Class for processing message attachments through extraction and further handling.

    The AttachmentsExtractionProcessor class is designed to handle attachments from incoming
    messages. It checks the type of messages and processes them if they support
    attachments. This includes extracting attachment data, replacing them with references,
    and streaming processed or original messages through a pipeline. The class provides a
    mechanism to toggle processing activity and ensures proper handling of messages with
    embedded attachment information.
    """

    def __init__(
        self,
        min_attachment_size: int,
        messages_streamer: streamer.Streamer,
        url_override: str,
        is_active: bool = True,
    ):
        """
        Initializes an object with essential components for managing message streaming
        and attachment extraction.

        Args:
            min_attachment_size: Minimum size for an attachment to be extracted.
            messages_streamer: The streamer that is responsible for managing
                messages broadcasts.
            url_override: A custom URL to override default configurations if set.
            is_active: Indicator of whether this instance is active. Default is True.
        """
        self._is_active = is_active
        self.extractor = attachments_extractor.AttachmentsExtractor(min_attachment_size)
        self.messages_streamer = messages_streamer
        self._url_override = url_override

        self.attachment_attributes = ["input", "output", "metadata"]

    def is_active(self) -> bool:
        return self._is_active

    def process(self, message: messages.BaseMessage) -> None:
        if not isinstance(message, messages.AttachmentSupportingMessage):
            return

        if self._is_active:
            # do attachment processing only if the processor is active
            try:
                self._process_attachments_in_message(message.original_message)
            except Exception as ex:
                LOGGER.error(
                    "Failed to process attachment support message: %s", ex, exc_info=ex
                )

        # put the original message into the streamer for further processing
        original_message = message.original_message
        setattr(original_message, constants.MARKER_ATTRIBUTE_NAME, True)
        self.messages_streamer.put(original_message, force=True)

    def _process_attachments_in_message(self, original: messages.BaseMessage) -> None:
        entity_details = entity_type_from_attachment_message(original)
        if entity_details is None:
            LOGGER.error(
                "Failed to extract entity details from message - %s. Skipping embedded attachments processing.",
                original.__class__.__name__,
            )
            return

        should_anonymize = (
            isinstance(original, messages.AnonymizableMessage)
            and opik.hooks.has_anonymizers()
        )
        if should_anonymize:
            # Turns bytes, tuples and models into what extraction can read, before
            # rules see their base64. Kept on the message: a generator is read once.
            for attribute in self.attachment_attributes:
                setattr(
                    original,
                    attribute,
                    jsonable_encoder.encode(getattr(original, attribute)),
                )

        original_fields = {
            attribute: getattr(original, attribute, None)
            for attribute in self.attachment_attributes
        }
        attachments: List[attachment_context.AttachmentWithContext] = []
        extracted_fields: Dict[str, Any] = {}

        try:
            for attribute, value in original_fields.items():
                if not value:
                    continue
                # Extraction replaces values in place, and metadata is shared with the
                # caller.
                extracted_fields[attribute] = copy.copy(value)
                results = self.extractor.extract_and_replace(
                    data=extracted_fields[attribute],
                    entity_type=entity_details.entity_type,
                    entity_id=entity_details.entity_id,
                    project_name=entity_details.project_name,
                    context=cast(Literal["input", "output", "metadata"], attribute),
                )
                attachments.extend(results)

            if len(attachments) == 0:
                LOGGER.debug(
                    "No attachments found in the message - %s.",
                    original.__class__.__name__,
                )
                return

            LOGGER.debug(
                "Extracted %d attachments from %s (entity: %s/%s)",
                len(attachments),
                original.__class__.__name__,
                entity_details.entity_type,
                entity_details.entity_id,
            )
            for attribute, value in extracted_fields.items():
                setattr(original, attribute, value)

            if should_anonymize:
                attachments_to_upload = self._anonymize_and_keep_referenced(
                    cast(messages.AnonymizableMessage, original), attachments
                )
            else:
                attachments_to_upload = attachments
        except Exception:
            # The message is sent or stored for replay without these attachments, so
            # it must keep the data itself.
            for attribute, value in original_fields.items():
                setattr(original, attribute, value)
            _delete_files(attachments)
            raise

        self._process_attachments(attachments_to_upload)

    def _anonymize_and_keep_referenced(
        self,
        original: messages.AnonymizableMessage,
        attachments: List[attachment_context.AttachmentWithContext],
    ) -> List[attachment_context.AttachmentWithContext]:
        """Anonymize the message after extraction, so that anonymizers do not scan the
        extracted base64, and drop attachments whose reference they removed."""
        # A rule for numbers would rewrite the digits of a file name and break the
        # reference, so anonymizers see one without digits.
        file_name_to_marker = {
            cast(str, attachment.attachment_data.file_name): _digit_free_marker(
                attachment
            )
            for attachment in attachments
        }
        self._replace_references_in_fields(original, file_name_to_marker)
        encoder_helpers.anonymize_message_in_place(original)
        referenced_markers = self._replace_references_in_fields(
            original,
            {marker: file_name for file_name, marker in file_name_to_marker.items()},
        )

        kept: List[attachment_context.AttachmentWithContext] = []
        dropped: List[attachment_context.AttachmentWithContext] = []
        for attachment in attachments:
            marker = file_name_to_marker[
                cast(str, attachment.attachment_data.file_name)
            ]
            (kept if marker in referenced_markers else dropped).append(attachment)
        _delete_files(dropped)
        return kept

    def _replace_references_in_fields(
        self, message: messages.AnonymizableMessage, replacements: Dict[str, str]
    ) -> Set[str]:
        found: Set[str] = set()
        for attribute in self.attachment_attributes:
            value, found_in_field = _replace_references(
                getattr(message, attribute), replacements
            )
            setattr(message, attribute, value)
            found |= found_in_field
        return found

    def _process_attachments(
        self, attachments: List[attachment_context.AttachmentWithContext]
    ) -> None:
        for attachment in attachments:
            create_attachment_message = converters.attachment_to_message(
                attachment_data=attachment.attachment_data,
                entity_type=attachment.entity_type,
                entity_id=attachment.entity_id,
                project_name=attachment.project_name,
                url_override=self._url_override,
                delete_after_upload=True,  # make sure to delete attachments after upload to avoid leaking space and data
            )
            self.messages_streamer.put(create_attachment_message, force=True)


def _digit_free_marker(attachment: attachment_context.AttachmentWithContext) -> str:
    extension = os.path.splitext(cast(str, attachment.attachment_data.file_name))[1]
    extension = re.sub(r"\d", "", extension)  # e.g. ".mp4"
    letters = "".join(random.choices(string.ascii_lowercase, k=12))
    return f"{attachment.context}-attachment-{letters}{extension}"


def _replace_references(
    data: Any, replacements: Dict[str, str]
) -> Tuple[Any, Set[str]]:
    """Replace each "[name]" by its replacement, and return the names that were found."""
    pattern = re.compile(
        r"\[(" + "|".join(re.escape(name) for name in replacements) + r")\]"
    )
    found: Set[str] = set()

    def replace_match(match: "re.Match[str]") -> str:
        found.add(match.group(1))
        return f"[{replacements[match.group(1)]}]"

    def replace(value: Any) -> Any:
        if isinstance(value, str):
            return pattern.sub(replace_match, value)
        if isinstance(value, dict):
            return {key: replace(item) for key, item in value.items()}
        if isinstance(value, (list, tuple)):
            return [replace(item) for item in value]
        return value

    return replace(data), found


def _delete_files(attachments: List[attachment_context.AttachmentWithContext]) -> None:
    for attachment in attachments:
        try:
            os.unlink(cast(str, attachment.attachment_data.data))
        except OSError as ex:
            LOGGER.warning("Failed to delete a temporary attachment file: %s", ex)


def entity_type_from_attachment_message(
    message: messages.BaseMessage,
) -> Optional[EntityDetails]:
    if isinstance(message, (messages.CreateSpanMessage, messages.UpdateSpanMessage)):
        return EntityDetails("span", message.span_id, project_name=message.project_name)
    elif isinstance(
        message, (messages.CreateTraceMessage, messages.UpdateTraceMessage)
    ):
        return EntityDetails(
            "trace", message.trace_id, project_name=message.project_name
        )
    else:
        return None
