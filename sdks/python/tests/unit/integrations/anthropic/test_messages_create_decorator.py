from opik.decorator import arguments_helpers
from opik.integrations.anthropic import messages_create_decorator


def _track_options(metadata):
    return arguments_helpers.TrackOptions(
        name="anthropic_messages_create",
        type="llm",
        tags=None,
        metadata=metadata,
        capture_input=True,
        ignore_arguments=None,
        capture_output=True,
        generations_aggregator=None,
        flush=False,
        project_name=None,
        create_duplicate_root_span=False,
        source=None,
    )


def _create(**kwargs):
    """Stand-in for ``client.messages.create``; only its name is used."""


def test_start_span_inputs_preprocessor__two_calls_on_one_client__second_span_has_no_kwargs_from_the_first():
    decorator = messages_create_decorator.AnthropicMessagesCreateDecorator(
        provider="anthropic"
    )
    client_metadata = {"base_url": "https://api.anthropic.com"}
    track_options = _track_options(client_metadata)

    decorator._start_span_inputs_preprocessor(
        func=_create,
        track_options=track_options,
        args=(),
        kwargs={
            "model": "claude-sonnet-4-5",
            "messages": [{"role": "user", "content": "first"}],
            "max_tokens": 10,
            "stop_sequences": ["STOP"],
        },
    )
    second = decorator._start_span_inputs_preprocessor(
        func=_create,
        track_options=track_options,
        args=(),
        kwargs={
            "model": "claude-sonnet-4-5",
            "messages": [{"role": "user", "content": "second"}],
            "max_tokens": 10,
        },
    )

    assert "stop_sequences" not in second.metadata
    assert second.metadata["created_from"] == "anthropic"
    assert second.metadata["base_url"] == "https://api.anthropic.com"
    assert client_metadata == {"base_url": "https://api.anthropic.com"}
