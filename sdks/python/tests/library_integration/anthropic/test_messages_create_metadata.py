import httpx2 as httpx
import anthropic
import pytest

import opik
from opik.integrations.anthropic import track_anthropic

MODEL = "claude-sonnet-4-5"

MESSAGE_PAYLOAD = {
    "id": "msg_1",
    "type": "message",
    "role": "assistant",
    "model": MODEL,
    "content": [{"type": "text", "text": "Some response"}],
    "stop_reason": "end_turn",
    "stop_sequence": None,
    "usage": {"input_tokens": 5, "output_tokens": 2},
}


@pytest.fixture
def anthropic_client():
    transport = httpx.MockTransport(
        lambda request: httpx.Response(200, json=MESSAGE_PAYLOAD)
    )
    return anthropic.Anthropic(
        api_key="fake-api-key", http_client=httpx.Client(transport=transport)
    )


def test_anthropic_messages_create__two_calls_on_one_client__second_span_has_no_kwargs_from_the_first(
    fake_backend, anthropic_client
):
    wrapped_client = track_anthropic(anthropic_client)

    wrapped_client.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=[{"role": "user", "content": "first"}],
        stop_sequences=["STOP"],
    )
    wrapped_client.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=[{"role": "user", "content": "second"}],
    )

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    first_span = fake_backend.trace_trees[0].spans[0]
    second_span = fake_backend.trace_trees[1].spans[0]

    assert first_span.metadata["stop_sequences"] == ["STOP"]
    assert "stop_sequences" not in second_span.metadata
    assert second_span.metadata["created_from"] == "anthropic"
