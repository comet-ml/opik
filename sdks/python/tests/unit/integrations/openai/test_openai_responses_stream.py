import json

import httpx
import openai
import pytest
from openai import _types as openai_types

import opik
from opik.integrations.openai import track_openai

MODEL = "gpt-4o-mini"

RESPONSE_PAYLOAD = {
    "id": "resp-1",
    "object": "response",
    "created_at": 1,
    "status": "completed",
    "model": MODEL,
    "output": [
        {
            "type": "message",
            "id": "msg-1",
            "status": "completed",
            "role": "assistant",
            "content": [
                {"type": "output_text", "text": "Some response", "annotations": []}
            ],
        }
    ],
    "parallel_tool_calls": True,
    "tool_choice": "auto",
    "tools": [],
    "usage": {
        "input_tokens": 5,
        "output_tokens": 2,
        "total_tokens": 7,
        "input_tokens_details": {"cached_tokens": 0},
        "output_tokens_details": {"reasoning_tokens": 0},
    },
}


def _stream_events_response(request: httpx.Request) -> httpx.Response:
    events = [
        {
            "type": "response.created",
            "sequence_number": 0,
            "response": {**RESPONSE_PAYLOAD, "status": "in_progress", "output": []},
        },
        {
            "type": "response.completed",
            "sequence_number": 1,
            "response": RESPONSE_PAYLOAD,
        },
    ]
    body = "".join(
        f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events
    )
    return httpx.Response(
        200, headers={"content-type": "text/event-stream"}, content=body.encode()
    )


def _is_logged_not_given_sentinel(value):
    # Span data is JSON-encoded before it is sent, so a sentinel arrives as its repr.
    return value in (repr(openai_types.NOT_GIVEN), repr(openai_types.omit))


def _assert_responses_span_logged_without_sentinels(fake_backend):
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]

    assert llm_span.input == {"input": "Tell a fact"}
    sentinel_metadata_keys = [
        key
        for key, value in llm_span.metadata.items()
        if _is_logged_not_given_sentinel(value)
    ]
    assert sentinel_metadata_keys == []

    assert llm_span.output["output"][0]["content"][0]["text"] == "Some response"
    assert llm_span.usage["total_tokens"] == 7


def test_openai_client_responses_stream__arguments_not_given_by_caller__not_logged(
    fake_backend,
):
    """`responses.stream()` calls `responses.create()` with every argument the caller
    left out set to OpenAI's "not given" sentinel."""
    openai_client = openai.OpenAI(
        api_key="fake-api-key",
        http_client=httpx.Client(
            transport=httpx.MockTransport(_stream_events_response)
        ),
    )
    wrapped_client = track_openai(openai_client)

    with wrapped_client.responses.stream(model=MODEL, input="Tell a fact") as stream:
        for _ in stream:
            pass
        assert stream.get_final_response().output_text == "Some response"

    opik.flush_tracker()

    _assert_responses_span_logged_without_sentinels(fake_backend)


@pytest.mark.asyncio
async def test_async_openai_client_responses_stream__arguments_not_given_by_caller__not_logged(
    fake_backend,
):
    openai_client = openai.AsyncOpenAI(
        api_key="fake-api-key",
        http_client=httpx.AsyncClient(
            transport=httpx.MockTransport(_stream_events_response)
        ),
    )
    wrapped_client = track_openai(openai_client)

    async with wrapped_client.responses.stream(
        model=MODEL, input="Tell a fact"
    ) as stream:
        async for _ in stream:
            pass
        final_response = await stream.get_final_response()
        assert final_response.output_text == "Some response"

    opik.flush_tracker()

    _assert_responses_span_logged_without_sentinels(fake_backend)
