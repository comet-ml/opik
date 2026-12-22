import base64
import datetime
import os
from typing import Any, Iterator, List, Optional
from unittest import mock

import httpx
import pytest

import opik
from opik.anonymizer import anonymizer, factory, recursive_anonymizer
from opik import jsonable_encoder
from opik.api_objects.attachment import decoder_base64
from opik.decorator import tracker
from opik.message_processing import (
    data_loss,
    encoder_helpers,
    messages,
    streamer_constructors,
)
from opik.message_processing.replay import db_manager, message_serialization
from opik.message_processing.preprocessing import constants
from opik.message_processing.processors import (
    attachments_extraction_processor,
    message_processors,
    online_message_processor,
)
from ...testlib import backend_emulator_message_processor

EMAIL_REGEX = r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"
EMAIL = "jane.doe@example.com"


@pytest.fixture
def email_anonymizer() -> Iterator[None]:
    opik.hooks.add_anonymizer(
        factory.create_anonymizer([{"regex": EMAIL_REGEX, "replace": "[EMAIL]"}])
    )
    yield
    opik.hooks.clear_anonymizers()


class _WholeFieldAnonymizer(anonymizer.Anonymizer):
    def anonymize(self, data: Any, **kwargs: Any) -> Any:
        return "[REDACTED]"


def test_anonymize_encoded_obj__error_info__only_message_and_traceback_anonymized():
    rules = factory.create_anonymizer(
        [
            {"regex": EMAIL_REGEX, "replace": "[EMAIL]"},
            {"regex": "ValueError", "replace": "[TYPE]"},
        ]
    )
    obj = {
        "error_info": {
            "exception_type": "ValueError",
            "message": f"bad user {EMAIL}",
            "traceback": f"ValueError: bad user {EMAIL}",
        }
    }

    result = encoder_helpers.anonymize_encoded_obj(
        obj=obj,
        fields_to_anonymize={"error_info"},
        anonymizers=[rules],
        object_type="span",
    )

    assert result["error_info"] == {
        "exception_type": "ValueError",
        "message": "bad user [EMAIL]",
        "traceback": "[TYPE]: bad user [EMAIL]",
    }


def test_anonymize_encoded_obj__error_info__field_name_names_the_string():
    seen = []

    class _Recording(anonymizer.Anonymizer):
        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            seen.append(kwargs["field_name"])
            return data

    encoder_helpers.anonymize_encoded_obj(
        obj={"error_info": {"exception_type": "E", "message": "m", "traceback": "t"}},
        fields_to_anonymize={"error_info"},
        anonymizers=[_Recording()],
        object_type="trace",
    )

    assert sorted(seen) == ["error_info.message", "error_info.traceback"]


def test_track__function_raises__error_info_anonymized_in_span_and_trace(
    fake_backend, email_anonymizer
):
    @tracker.track
    def f(x):
        raise ValueError(f"bad user {EMAIL}")

    with pytest.raises(ValueError):
        f(1)
    tracker.flush_tracker()

    for tree in (fake_backend.trace_trees[0], fake_backend.span_trees[0]):
        assert tree.error_info["exception_type"] == "ValueError"
        assert tree.error_info["message"] == "bad user [EMAIL]"
        assert EMAIL not in tree.error_info["traceback"]
        assert "[EMAIL]" in tree.error_info["traceback"]


def test_track__whole_field_anonymizer_and_function_raises__span_and_trace_kept(
    fake_backend,
):
    @tracker.track
    def f(x):
        raise ValueError(f"bad user {EMAIL}")

    opik.hooks.add_anonymizer(_WholeFieldAnonymizer())
    try:
        with pytest.raises(ValueError):
            f(1)
        tracker.flush_tracker()
    finally:
        opik.hooks.clear_anonymizers()

    assert len(fake_backend.trace_trees) == 1
    assert len(fake_backend.span_trees) == 1
    for tree in (fake_backend.trace_trees[0], fake_backend.span_trees[0]):
        assert tree.error_info == {
            "exception_type": "ValueError",
            "message": "[REDACTED]",
            "traceback": "[REDACTED]",
        }


def _update_span_message(error_info, input=None):
    return messages.UpdateSpanMessage(
        span_id="span-id",
        parent_span_id=None,
        trace_id="trace-id",
        project_name="project",
        end_time=datetime.datetime.now(),
        input=input,
        output=None,
        metadata=None,
        tags=None,
        usage=None,
        model=None,
        provider=None,
        error_info=error_info,
        total_cost=None,
        source="sdk",
    )


def _update_trace_message(error_info, input=None):
    return messages.UpdateTraceMessage(
        trace_id="trace-id",
        project_name="project",
        end_time=datetime.datetime.now(),
        input=input,
        output=None,
        metadata=None,
        tags=None,
        error_info=error_info,
        thread_id=None,
        source="sdk",
    )


@pytest.mark.parametrize(
    "make_message,rest_call",
    [
        (_update_span_message, ("spans", "update_span")),
        (_update_trace_message, ("traces", "update_trace")),
    ],
)
def test_message_processor__update_with_error_info__error_info_anonymized(
    make_message, rest_call, email_anonymizer
):
    rest_client = mock.Mock()
    processor = online_message_processor.OpikMessageProcessor(
        rest_client=rest_client,
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=mock.Mock(),
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )
    message = make_message(
        {
            "exception_type": "ValueError",
            "message": f"bad user {EMAIL}",
            "traceback": f"tb {EMAIL}",
        }
    )

    processor.process(message)

    resource, method = rest_call
    sent = getattr(getattr(rest_client, resource), method).call_args.kwargs
    assert sent["error_info"] == {
        "exception_type": "ValueError",
        "message": "bad user [EMAIL]",
        "traceback": "tb [EMAIL]",
    }


_ATTACHMENT_MIN_SIZE = 256_000


def _large_base64_pdf() -> str:
    raw = b"%PDF-1.4\n" + EMAIL.encode() + b"\n" + b"A" * 400_000
    return base64.b64encode(raw).decode()


@pytest.fixture
def backend_with_attachment_extraction(fake_file_upload_manager, fake_replay_manager):
    emulator = backend_emulator_message_processor.BackendEmulatorMessageProcessor(
        file_upload_manager=fake_file_upload_manager
    )
    streamer = streamer_constructors.construct_online_streamer(
        file_uploader=fake_file_upload_manager,
        use_batching=True,
        use_attachment_extraction=True,
        min_base64_embedded_attachment_size=_ATTACHMENT_MIN_SIZE,
        n_consumers=1,
        max_queue_size=None,
        message_processor=message_processors.ChainedMessageProcessor([emulator]),
        url_override="http://localhost",
        fallback_replay_manager=fake_replay_manager,
        data_loss_tracker=data_loss.DataLossTracker(),
    )
    with mock.patch.object(
        streamer_constructors,
        "construct_online_streamer",
        mock.Mock(return_value=streamer),
    ):
        yield emulator
    streamer.close(flush=False)


@pytest.fixture
def extracted_temp_files() -> Iterator[List[str]]:
    """Paths of the files that attachment extraction writes during a test."""
    paths: List[str] = []
    original_decode = decoder_base64.Base64AttachmentDecoder.decode

    def decode(*args: Any, **kwargs: Any) -> Any:
        result = original_decode(*args, **kwargs)
        if result is not None:
            paths.append(result.data)
        return result

    with mock.patch.object(decoder_base64.Base64AttachmentDecoder, "decode", decode):
        yield paths
    for path in paths:
        if os.path.exists(path):
            os.unlink(path)


def _attachment_messages(streamer: mock.Mock) -> List[messages.CreateAttachmentMessage]:
    return [
        call.args[0]
        for call in streamer.put.call_args_list
        if isinstance(call.args[0], messages.CreateAttachmentMessage)
    ]


def _uploaded_attachments(emulator) -> List[Any]:
    return list(emulator.span_trees[0].attachments or []) + list(
        emulator.trace_trees[0].attachments or []
    )


class _InputRedactingAnonymizer(anonymizer.Anonymizer):
    def anonymize(self, data: Any, **kwargs: Any) -> Any:
        if kwargs["field_name"] == "input":
            return {"document": "[REDACTED]"}
        return data


def test_track__anonymizer_replaces_input_with_large_base64__nothing_uploaded(
    backend_with_attachment_extraction,
):
    @tracker.track
    def f(document: str) -> str:
        return "ok"

    opik.hooks.add_anonymizer(_InputRedactingAnonymizer())
    try:
        f(_large_base64_pdf())
        tracker.flush_tracker()
    finally:
        opik.hooks.clear_anonymizers()

    emulator = backend_with_attachment_extraction
    assert emulator.span_trees[0].input == {"document": "[REDACTED]"}
    assert emulator.trace_trees[0].input == {"document": "[REDACTED]"}
    assert _uploaded_attachments(emulator) == []


class _SuffixAnonymizer(recursive_anonymizer.RecursiveAnonymizer):
    def anonymize_text(self, data: str, **kwargs: Any) -> str:
        if data.startswith("note"):
            return data + "*"
        return data


def test_track__input_with_large_base64__anonymizers_applied_once_and_attachment_uploaded(
    backend_with_attachment_extraction,
):
    @tracker.track
    def f(document: str, note: str) -> str:
        return "ok"

    opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        f(_large_base64_pdf(), "note")
        tracker.flush_tracker()
    finally:
        opik.hooks.clear_anonymizers()

    emulator = backend_with_attachment_extraction
    for tree in (emulator.span_trees[0], emulator.trace_trees[0]):
        assert tree.input["note"] == "note*"
        assert tree.input["document"].startswith("[")
    assert len(_uploaded_attachments(emulator)) == 2


class _LongestTextAnonymizer(recursive_anonymizer.RecursiveAnonymizer):
    def __init__(self) -> None:
        super().__init__()
        self.longest = 0

    def anonymize_text(self, data: str, **kwargs: Any) -> str:
        self.longest = max(self.longest, len(data))
        return data


def test_attachment_extraction__large_base64__anonymizers_do_not_see_the_base64(
    extracted_temp_files,
):
    message = _update_span_message(
        error_info=None, input={"document": _large_base64_pdf()}
    )
    longest_text = _LongestTextAnonymizer()

    opik.hooks.add_anonymizer(longest_text)
    try:
        _extract_attachments(message)
    finally:
        opik.hooks.clear_anonymizers()

    assert 0 < longest_text.longest < 1000


@pytest.mark.parametrize(
    "regex",
    [
        r"\b[A-Za-z0-9]{32,}\b",  # long tokens: would rewrite the base64 text
        r"\b\d{4,}\b",  # numbers: would rewrite the attachment's file name
    ],
)
def test_attachment_extraction__broad_regex_rule__attachment_uploaded_and_referenced(
    regex, extracted_temp_files
):
    message = _update_span_message(
        error_info=None,
        input={"items": [f"see {_large_base64_pdf()} and 123456"]},
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(
        factory.create_anonymizer([{"regex": regex, "replace": "[X]"}])
    )
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    (attachment_message,) = _attachment_messages(streamer)
    assert message.input["items"][0].startswith(f"see [{attachment_message.file_name}]")
    with open(attachment_message.file_path, "rb") as file:
        assert file.read() == base64.b64decode(_large_base64_pdf())
    os.unlink(attachment_message.file_path)


def test_attachment_extraction__anonymizer_removes_one_of_two_files__only_the_other_uploaded(
    extracted_temp_files,
):
    class _DropDraftAnonymizer(anonymizer.Anonymizer):
        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            if kwargs["field_name"] != "input":
                return data
            return {**data, "draft": "[REMOVED]"}

    message = _update_span_message(
        error_info=None,
        input={"draft": _large_base64_pdf(), "final": _large_base64_pdf()},
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(_DropDraftAnonymizer())
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    (attachment_message,) = _attachment_messages(streamer)
    assert message.input == {
        "draft": "[REMOVED]",
        "final": f"[{attachment_message.file_name}]",
    }
    assert [os.path.exists(path) for path in extracted_temp_files] == [False, True]
    os.unlink(attachment_message.file_path)


def test_attachment_extraction__bytes_and_tuple_values__extracted_before_rules_run(
    extracted_temp_files,
):
    document = _large_base64_pdf()
    message = _update_span_message(
        error_info=None,
        input={"raw": base64.b64decode(document), "documents": (document,)},
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(
        factory.create_anonymizer([{"regex": r"[A-Za-z0-9]{32,}", "replace": "[X]"}])
    )
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    raw, in_tuple = _attachment_messages(streamer)
    assert message.input == {
        "raw": f"[{raw.file_name}]",
        "documents": [f"[{in_tuple.file_name}]"],
    }


def test_attachment_extraction__generator_value_without_files__value_kept():
    message = _update_span_message(
        error_info=None, input={"notes": (note for note in ["note", "other"])}
    )

    opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        _extract_attachments(message)
        encoder_helpers.anonymize_message_in_place(message)
    finally:
        opik.hooks.clear_anonymizers()

    assert message.input == {"notes": ["note*", "other"]}


def test_attachment_extraction__digit_in_file_extension__reference_kept(
    extracted_temp_files,
):
    video = b"\x00\x00\x00\x20ftypisom" + b"A" * 400_000
    message = _update_span_message(
        error_info=None, input={"video": base64.b64encode(video).decode()}
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(
        factory.create_anonymizer([{"regex": r"\d", "replace": "[X]"}])
    )
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    (attachment_message,) = _attachment_messages(streamer)
    assert attachment_message.file_name.endswith(".mp4")
    assert message.input == {"video": f"[{attachment_message.file_name}]"}


@pytest.mark.parametrize("with_anonymizer", [True, False])
def test_attachment_extraction__metadata_shared_with_caller__caller_dict_unchanged(
    with_anonymizer, extracted_temp_files
):
    metadata = {"document": _large_base64_pdf()}
    message = _update_span_message(error_info=None)
    message.metadata = metadata
    streamer = mock.Mock()

    if with_anonymizer:
        opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    (attachment_message,) = _attachment_messages(streamer)
    assert message.metadata == {"document": f"[{attachment_message.file_name}]"}
    assert metadata == {"document": _large_base64_pdf()}


def test_attachment_extraction__anonymizer_returns_tuple__reference_kept(
    extracted_temp_files,
):
    class _TupleAnonymizer(anonymizer.Anonymizer):
        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            return {"documents": (data["document"],)}

    message = _update_span_message(
        error_info=None, input={"document": _large_base64_pdf()}
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(_TupleAnonymizer())
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    (attachment_message,) = _attachment_messages(streamer)
    assert message.input == {"documents": [f"[{attachment_message.file_name}]"]}


def test_attachment_extraction__extraction_fails_on_a_later_field__message_unchanged(
    extracted_temp_files,
):
    document = _large_base64_pdf()
    message = _update_span_message(error_info=None, input={"document": document})
    message.metadata = {}
    message.metadata["self"] = message.metadata

    _extract_attachments(message)

    assert message.input == {"document": document}
    assert [os.path.exists(path) for path in extracted_temp_files] == [False]


def test_attachment_extraction__anonymizer_fails__message_keeps_its_data_for_replay(
    extracted_temp_files,
):
    document = _large_base64_pdf()
    message = _update_span_message(
        error_info=None, input={"document": document, "note": "note"}
    )
    streamer = mock.Mock()

    opik.hooks.add_anonymizer(_UnreachableServiceAnonymizer())
    try:
        _extract_attachments(message, streamer)
    finally:
        opik.hooks.clear_anonymizers()

    assert message.input == {"document": document, "note": "note"}
    assert _attachment_messages(streamer) == []
    assert len(extracted_temp_files) == 1
    assert not os.path.exists(extracted_temp_files[0])


def test_message_serialization__anonymized_survives_replay_round_trip():
    message = _update_span_message(error_info=None)
    message.anonymized_through = 3

    restored = message_serialization.deserialize_message(
        messages.UpdateSpanMessage,
        message_serialization.serialize_message(message),
    )

    assert restored.anonymized_through == 3
    assert "anonymized_through" not in restored.as_payload_dict()


def _extract_attachments(
    message: messages.BaseMessage, streamer: Optional[mock.Mock] = None
) -> messages.BaseMessage:
    processor = attachments_extraction_processor.AttachmentsExtractionProcessor(
        min_attachment_size=_ATTACHMENT_MIN_SIZE,
        messages_streamer=streamer or mock.Mock(),
        url_override="http://localhost",
    )
    processor.process(messages.AttachmentSupportingMessage(message))
    return message


def test_attachment_extraction__message_replayed__anonymizers_applied_once():
    message = _update_span_message(
        error_info={"exception_type": "E", "message": "note", "traceback": "t"},
        input={"note": "note", "document": _large_base64_pdf()},
    )

    opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        _extract_attachments(message)
        replayed = message_serialization.deserialize_message(
            messages.UpdateSpanMessage,
            message_serialization.serialize_message(message),
        )
        assert not hasattr(replayed, constants.MARKER_ATTRIBUTE_NAME)
        _extract_attachments(replayed)
    finally:
        opik.hooks.clear_anonymizers()

    assert replayed.input["note"] == "note*"
    assert replayed.error_info["message"] == "note*"


@pytest.mark.parametrize("make_message", [_update_span_message, _update_trace_message])
def test_message_processor__no_server_connection__message_stored_anonymized(
    make_message, email_anonymizer
):
    replay_manager = mock.Mock()
    replay_manager.has_server_connection = False
    processor = online_message_processor.OpikMessageProcessor(
        rest_client=mock.Mock(),
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=replay_manager,
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )
    message = make_message(
        error_info={"exception_type": "E", "message": EMAIL, "traceback": EMAIL},
        input={"question": EMAIL},
    )

    processor.process(message)

    stored = replay_manager.register_message.call_args.args[0]
    stored_json = message_serialization.serialize_message(stored)
    assert EMAIL not in stored_json
    assert stored.input == {"question": "[EMAIL]"}


def test_message_processor__update_span__anonymizers_applied_once():
    rest_client = mock.Mock()
    processor = online_message_processor.OpikMessageProcessor(
        rest_client=rest_client,
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=mock.Mock(),
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )
    message = _update_span_message(
        error_info={"exception_type": "E", "message": "note", "traceback": "t"},
        input={"note": "note"},
    )

    opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        processor.process(message)
    finally:
        opik.hooks.clear_anonymizers()

    sent = rest_client.spans.update_span.call_args.kwargs
    assert sent["input"] == {"note": "note*"}
    assert sent["error_info"]["message"] == "note*"


def test_message_processor__anonymizers_registered__input_encoded_once():
    rest_client = mock.Mock()
    processor = online_message_processor.OpikMessageProcessor(
        rest_client=rest_client,
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=mock.Mock(),
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )
    message = _update_span_message(error_info=None, input={"note": "note"})
    encoded_with_input = []

    def encode(obj, *args, **kwargs):
        if isinstance(obj, dict) and "input" in obj:
            encoded_with_input.append(obj)
        return original_encode(obj, *args, **kwargs)

    original_encode = jsonable_encoder.encode
    opik.hooks.add_anonymizer(_SuffixAnonymizer())
    try:
        with mock.patch.object(jsonable_encoder, "encode", side_effect=encode):
            processor.process(message)
    finally:
        opik.hooks.clear_anonymizers()

    assert len(encoded_with_input) == 1
    assert rest_client.spans.update_span.call_args.kwargs["input"] == {"note": "note*"}


class _TagAnonymizer(recursive_anonymizer.RecursiveAnonymizer):
    def __init__(self, tag: str) -> None:
        super().__init__()
        self.tag = tag

    def anonymize_text(self, data: str, **kwargs: Any) -> str:
        return data + self.tag if data.startswith("note") else data


def _online_processor(rest_client=None, replay_manager=None):
    return online_message_processor.OpikMessageProcessor(
        rest_client=rest_client or mock.Mock(),
        file_upload_manager=mock.Mock(),
        fallback_replay_manager=replay_manager or mock.Mock(),
        unauthorized_message_types_registry=mock.Mock(),
        data_loss_tracker=mock.Mock(),
    )


def test_message_processor__anonymizer_added_after_message_anonymized__new_anonymizer_applied():
    rest_client = mock.Mock()
    message = _update_span_message(
        error_info={"exception_type": "E", "message": "note", "traceback": "t"},
        input={"note": "note"},
    )
    opik.hooks.add_anonymizer(_TagAnonymizer("a"))
    try:
        encoder_helpers.anonymize_message_in_place(message)
        opik.hooks.add_anonymizer(_TagAnonymizer("b"))
        _online_processor(rest_client).process(message)
    finally:
        opik.hooks.clear_anonymizers()

    sent = rest_client.spans.update_span.call_args.kwargs
    assert sent["input"] == {"note": "noteab"}
    assert sent["error_info"]["message"] == "noteab"


def test_anonymize_message_in_place__registry_cleared_after_check__message_not_marked():
    message = _update_span_message(error_info=None, input={"note": "note"})

    with mock.patch.object(opik.hooks, "has_anonymizers", return_value=True):
        encoder_helpers.anonymize_message_in_place(message)

    opik.hooks.add_anonymizer(_TagAnonymizer("a"))
    try:
        rest_client = mock.Mock()
        _online_processor(rest_client).process(message)
    finally:
        opik.hooks.clear_anonymizers()

    assert rest_client.spans.update_span.call_args.kwargs["input"] == {"note": "notea"}


class _UnreachableServiceAnonymizer(anonymizer.Anonymizer):
    def anonymize(self, data: Any, **kwargs: Any) -> Any:
        raise httpx.ConnectError("anonymization service unreachable")


def test_message_processor__anonymizer_connection_error__message_kept_for_replay():
    replay_manager = mock.Mock(has_server_connection=True)
    message = _update_span_message(error_info=None, input={"note": "note"})

    opik.hooks.add_anonymizer(_UnreachableServiceAnonymizer())
    try:
        _online_processor(replay_manager=replay_manager).process(message)
    finally:
        opik.hooks.clear_anonymizers()

    replay_manager.register_message.assert_called_once_with(
        message, status=db_manager.MessageStatus.failed
    )
    replay_manager.message_sent_failed.assert_not_called()


def test_anonymize_message_in_place__anonymizer_registered_twice__second_registration_applied():
    tagger = _TagAnonymizer("a")
    late = _update_span_message(error_info=None, input={"note": "note"})
    fresh = _update_span_message(error_info=None, input={"note": "note"})

    opik.hooks.add_anonymizer(tagger)
    try:
        encoder_helpers.anonymize_message_in_place(late)
        opik.hooks.add_anonymizer(tagger)
        encoder_helpers.anonymize_message_in_place(late)
        encoder_helpers.anonymize_message_in_place(fresh)
    finally:
        opik.hooks.clear_anonymizers()

    assert fresh.input == {"note": "noteaa"}
    assert late.input == fresh.input


def test_get_anonymizers__returned_list_changed__registered_anonymizers_unchanged():
    message = _update_span_message(error_info=None, input={"note": "note"})

    opik.hooks.add_anonymizer(_TagAnonymizer("a"))
    try:
        encoder_helpers.anonymize_message_in_place(message)
        opik.hooks.get_anonymizers().clear()
        opik.hooks.add_anonymizer(_TagAnonymizer("b"))
        encoder_helpers.anonymize_message_in_place(message)
    finally:
        opik.hooks.clear_anonymizers()

    assert message.input == {"note": "noteab"}
