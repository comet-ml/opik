import anthropic
import httpx2 as httpx
import pytest

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.anthropic import track_anthropic

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

MODEL = "claude-sonnet-4-5"
BASE_URL = "https://api.anthropic.com"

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

EXPECTED_USAGE = {
    "completion_tokens": 2,
    "prompt_tokens": 5,
    "total_tokens": 7,
    "original_usage.input_tokens": 5,
    "original_usage.output_tokens": 2,
}


@pytest.fixture
def anthropic_client():
    transport = httpx.MockTransport(
        lambda request: httpx.Response(200, json=MESSAGE_PAYLOAD)
    )
    return anthropic.Anthropic(
        api_key="fake-api-key", http_client=httpx.Client(transport=transport)
    )


def _expected_trace_tree(messages, output_content, request_metadata):
    # The response part of the metadata (id, stop_reason, usage...) depends on
    # the anthropic version, so only the request part is pinned here.
    metadata = ANY_DICT.containing(
        {"base_url": BASE_URL, "created_from": "anthropic", **request_metadata}
    )
    return TraceModel(
        id=ANY_BUT_NONE,
        name="anthropic_messages_create",
        input={"messages": messages},
        output={"content": output_content},
        tags=["anthropic"],
        metadata=metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="anthropic_messages_create",
                input={"messages": messages},
                output={"content": output_content},
                tags=["anthropic"],
                metadata=metadata,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                type="llm",
                usage=EXPECTED_USAGE,
                model=MODEL,
                provider="anthropic",
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )


def test_anthropic_messages_create__two_calls_on_one_client__second_span_has_no_kwargs_from_the_first(
    fake_backend, anthropic_client
):
    wrapped_client = track_anthropic(anthropic_client)
    first_messages = [{"role": "user", "content": "first"}]
    second_messages = [{"role": "user", "content": "second"}]

    first_response = wrapped_client.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=first_messages,
        stop_sequences=["STOP"],
    )
    second_response = wrapped_client.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=second_messages,
    )

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    assert_equal(
        _expected_trace_tree(
            first_messages,
            first_response.model_dump()["content"],
            {"model": MODEL, "max_tokens": 10, "stop_sequences": ["STOP"]},
        ),
        fake_backend.trace_trees[0],
    )
    assert_equal(
        _expected_trace_tree(
            second_messages,
            second_response.model_dump()["content"],
            {"model": MODEL, "max_tokens": 10},
        ),
        fake_backend.trace_trees[1],
    )
    # ANY_DICT.containing cannot express absence: check the leaked key directly.
    assert "stop_sequences" not in fake_backend.trace_trees[1].spans[0].metadata
    assert "stop_sequences" not in fake_backend.trace_trees[1].metadata
