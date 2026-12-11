import json

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

MODEL = "gpt-4o-mini"

MESSAGES = [{"role": "user", "content": "Tell a fact"}]

COMPLETION_PAYLOAD = {
    "id": "chatcmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": MODEL,
    "choices": [
        {
            "index": 0,
            "finish_reason": "stop",
            "message": {"role": "assistant", "content": "Some response"},
        }
    ],
    "usage": {"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7},
}

COMPLETION_CHUNK_PAYLOAD = {
    "id": "chatcmpl-1",
    "object": "chat.completion.chunk",
    "created": 1,
    "model": MODEL,
    "choices": [
        {
            "index": 0,
            "finish_reason": "stop",
            "delta": {"role": "assistant", "content": "Some response"},
        }
    ],
}

# What openai-agents and pydantic-ai pass for the settings the caller left unset.
NOT_GIVEN_ARGUMENTS = {
    "tools": openai.omit,
    "temperature": openai.omit,
    "stream": openai.omit,
    "store": openai.omit,
    "timeout": openai.NOT_GIVEN,
}


def _completion_response(request: httpx.Request) -> httpx.Response:
    if json.loads(request.content).get("stream") is True:
        body = f"data: {json.dumps(COMPLETION_CHUNK_PAYLOAD)}\n\ndata: [DONE]\n\n"
        return httpx.Response(
            200, headers={"content-type": "text/event-stream"}, content=body.encode()
        )

    return httpx.Response(200, json=COMPLETION_PAYLOAD)


def _is_logged_not_given_sentinel(value):
    # Span data is JSON-encoded before it is sent, so a sentinel arrives as its repr.
    return value in (repr(openai.NOT_GIVEN), repr(openai.omit))


def _assert_llm_span_logged_without_not_given_arguments(fake_backend):
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]

    assert llm_span.input == {"messages": MESSAGES}
    sentinel_metadata_keys = [
        key
        for key, value in llm_span.metadata.items()
        if _is_logged_not_given_sentinel(value)
    ]
    assert sentinel_metadata_keys == []

    assert llm_span.output["choices"][0]["message"]["content"] == "Some response"


def test_openai_client_chat_completions_create__arguments_not_given__not_logged(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(
                transport=httpx.MockTransport(_completion_response)
            ),
        )
    )

    completion = wrapped_client.chat.completions.create(
        model=MODEL, messages=MESSAGES, **NOT_GIVEN_ARGUMENTS
    )

    assert completion.choices[0].message.content == "Some response"

    opik.flush_tracker()

    _assert_llm_span_logged_without_not_given_arguments(fake_backend)


@pytest.mark.asyncio
async def test_async_openai_client_chat_completions__arguments_not_given__not_logged(
    fake_backend,
):
    """openai-agents' OpenAIChatCompletionsModel calls the async client like this."""
    wrapped_client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(
                transport=httpx.MockTransport(_completion_response)
            ),
        )
    )

    completion = await wrapped_client.chat.completions.create(
        model=MODEL, messages=MESSAGES, **NOT_GIVEN_ARGUMENTS
    )

    assert completion.choices[0].message.content == "Some response"

    opik.flush_tracker()

    _assert_llm_span_logged_without_not_given_arguments(fake_backend)


def test_openai_client_chat_completions_stream__arguments_not_given__not_logged(
    fake_backend,
):
    """`stream()` calls `create(stream=True)` and passes `timeout` as the
    `not_given` sentinel, which is a different instance from `NOT_GIVEN`."""
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(
                transport=httpx.MockTransport(_completion_response)
            ),
        )
    )

    with wrapped_client.chat.completions.stream(
        model=MODEL, messages=MESSAGES
    ) as stream:
        for _ in stream:
            pass
        assert stream.get_final_completion().choices[0].message.content == (
            "Some response"
        )

    opik.flush_tracker()

    _assert_llm_span_logged_without_not_given_arguments(fake_backend)
