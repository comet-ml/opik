import asyncio
import json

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


def _mock_transport(sent_requests):
    def handler(request):
        sent_requests.append(request)
        return httpx.Response(200, json=MESSAGE_PAYLOAD)

    return httpx.MockTransport(handler)


def test_anthropic_messages_create__extra_headers__header_values_left_out_of_metadata(
    fake_backend,
):
    sent_requests = []
    client = anthropic.Anthropic(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=_mock_transport(sent_requests)),
    )
    wrapped_client = track_anthropic(client)
    extra_headers = {"X-Gateway-Key": "fake-header-value", "X-Request-Id": "1"}

    wrapped_client.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=[{"role": "user", "content": "Hello"}],
        extra_headers=extra_headers,
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["extra_headers"] == {"X-Gateway-Key": "***", "X-Request-Id": "***"}
    assert metadata["max_tokens"] == 10
    assert sent_requests[0].headers["X-Gateway-Key"] == "fake-header-value"
    assert extra_headers == {"X-Gateway-Key": "fake-header-value", "X-Request-Id": "1"}


def test_anthropic_beta_messages_create__mcp_servers__authorization_token_left_out_of_metadata(
    fake_backend,
):
    sent_requests = []
    client = anthropic.Anthropic(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=_mock_transport(sent_requests)),
    )
    wrapped_client = track_anthropic(client)
    mcp_servers = [
        {
            "type": "url",
            "url": "https://mcp.example.com/sse",
            "name": "example",
            "authorization_token": "fake-mcp-token",
        }
    ]

    wrapped_client.beta.messages.create(
        model=MODEL,
        max_tokens=10,
        messages=[{"role": "user", "content": "Hello"}],
        mcp_servers=mcp_servers,
        betas=["mcp-client-2025-04-04"],
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["mcp_servers"] == [
        {"type": "url", "url": "https://mcp.example.com/sse", "name": "example"}
    ]
    assert metadata["betas"] == ["mcp-client-2025-04-04"]
    assert "fake-mcp-token" in sent_requests[0].content.decode()
    assert mcp_servers[0]["authorization_token"] == "fake-mcp-token"


def test_async_anthropic_messages_stream__extra_headers__header_values_left_out_of_metadata(
    fake_backend,
):
    stream_body = "".join(
        f"event: {event['type']}\ndata: {json.dumps(event)}\n\n"
        for event in [
            {"type": "message_start", "message": {**MESSAGE_PAYLOAD, "content": []}},
            {
                "type": "content_block_start",
                "index": 0,
                "content_block": {"type": "text", "text": ""},
            },
            {
                "type": "content_block_delta",
                "index": 0,
                "delta": {"type": "text_delta", "text": "Some response"},
            },
            {"type": "content_block_stop", "index": 0},
            {
                "type": "message_delta",
                "delta": {"stop_reason": "end_turn", "stop_sequence": None},
                "usage": {"output_tokens": 2},
            },
            {"type": "message_stop"},
        ]
    )
    transport = httpx.MockTransport(
        lambda request: httpx.Response(
            200,
            content=stream_body.encode(),
            headers={"content-type": "text/event-stream"},
        )
    )
    client = anthropic.AsyncAnthropic(
        api_key="fake-api-key", http_client=httpx.AsyncClient(transport=transport)
    )
    wrapped_client = track_anthropic(client)

    async def run():
        async with wrapped_client.messages.stream(
            model=MODEL,
            max_tokens=10,
            messages=[{"role": "user", "content": "Hello"}],
            extra_headers={"X-Gateway-Key": "fake-header-value"},
        ) as stream:
            async for _ in stream:
                pass

    asyncio.run(run())
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["extra_headers"] == {"X-Gateway-Key": "***"}
    assert "fake-header-value" not in json.dumps(metadata, default=str)
