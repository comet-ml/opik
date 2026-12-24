import asyncio
import json
import logging

import litellm

import opik
from opik.evaluation.models.litellm import litellm_chat_model
from opik.integrations.litellm import track_completion

MESSAGES = [{"role": "user", "content": "Hello"}]

CONNECTION_ARGUMENTS = {
    "aws_session_token": "fake-session-token",
    "aws_web_identity_token": "fake-web-identity-token",
    "aws_role_name": "fake-role-name",
    "aws_external_id": "fake-external-id",
    "vertex_credentials": "fake-vertex-credentials",
    "langfuse_secret_key": "fake-langfuse-secret",
    "token": "fake-provider-token",
    "apikey": "fake-provider-apikey",
    "oci_key": "fake-oci-key",
    "gigachat_access_token": "fake-gigachat-token",
}
FAKE_VALUES = list(CONNECTION_ARGUMENTS.values()) + ["fake-header-value"]


def _assert_metadata_has_no_connection_values(metadata):
    serialized = json.dumps(metadata, default=str)
    for value in FAKE_VALUES:
        assert value not in serialized
    for name in CONNECTION_ARGUMENTS:
        assert name not in metadata


def test_track_completion__connection_arguments__left_out_of_span_metadata(
    fake_backend,
):
    extra_headers = {"Authorization": "fake-header-value", "X-Request-Id": "1"}

    track_completion()(litellm.completion)(
        model="gpt-4o-mini",
        messages=MESSAGES,
        mock_response="ok",
        temperature=0.5,
        prompt_cache_key="cache-key-1",
        extra_headers=extra_headers,
        headers={"X-Custom": "fake-header-value"},
        **CONNECTION_ARGUMENTS,
    )
    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    _assert_metadata_has_no_connection_values(span.metadata)
    assert span.metadata["extra_headers"] == {
        "Authorization": "***",
        "X-Request-Id": "***",
    }
    assert span.metadata["headers"] == {"X-Custom": "***"}
    assert span.metadata["temperature"] == 0.5
    assert span.metadata["prompt_cache_key"] == "cache-key-1"
    assert span.metadata["mock_response"] == "ok"
    assert span.input == {"messages": MESSAGES}
    assert extra_headers == {
        "Authorization": "fake-header-value",
        "X-Request-Id": "1",
    }


def test_track_completion__acompletion_stream_with_connection_arguments__left_out_of_span_metadata(
    fake_backend,
):
    async def run():
        stream = await track_completion()(litellm.acompletion)(
            model="gpt-4o-mini",
            messages=MESSAGES,
            mock_response="ok",
            stream=True,
            extra_headers={"Authorization": "fake-header-value"},
            **CONNECTION_ARGUMENTS,
        )
        async for _ in stream:
            pass

    asyncio.run(run())
    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    _assert_metadata_has_no_connection_values(span.metadata)
    assert span.metadata["extra_headers"] == {"Authorization": "***"}


def test_litellm_chat_model__connection_arguments__left_out_of_span_metadata(
    fake_backend, monkeypatch
):
    # The unit test workflow turns this off for the whole run.
    monkeypatch.setenv("OPIK_ENABLE_LITELLM_MODELS_MONITORING", "true")

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-4o-mini",
        mock_response="ok",
        extra_headers={"Authorization": "fake-header-value"},
        **CONNECTION_ARGUMENTS,
    )

    model.generate_string("Hello")
    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    _assert_metadata_has_no_connection_values(span.metadata)
    assert span.metadata["extra_headers"] == {"Authorization": "***"}


class _UnreadableOptions(dict):
    def items(self):
        raise RuntimeError("cannot be read")


def test_track_completion__option_that_cannot_be_read__span_logged_without_it(
    fake_backend, caplog
):
    with caplog.at_level(logging.DEBUG, logger="opik"):
        track_completion()(litellm.completion)(
            model="gpt-4o-mini",
            messages=MESSAGES,
            mock_response="ok",
            temperature=0.5,
            api_key="fake-provider-key",
            extra_body=_UnreadableOptions(api_key="fake-nested-key"),
        )
        opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    assert span.metadata["extra_body"] == "***"
    assert span.metadata["temperature"] == 0.5
    assert span.input == {"messages": MESSAGES}
    assert "fake-provider-key" not in caplog.text
    assert "fake-nested-key" not in caplog.text
