import asyncio

import httpx

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.mistral import mistralai_imports, track_mistral
from ... import llm_constants
from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

# These tests serve the Mistral API from an httpx mock transport, so they run
# without MISTRAL_API_KEY against whichever mistralai release is installed.

MODEL = llm_constants.MISTRAL_SMALL
ANSWER = "Paris."
MESSAGES = [{"role": "user", "content": "Capital of France?"}]

COMPLETION = {
    "id": "cmpl-e5cc70bb28c444948073e77776eb30ef",
    "object": "chat.completion",
    "created": 1758000000,
    "model": MODEL,
    "choices": [
        {
            "index": 0,
            "message": {"role": "assistant", "content": ANSWER},
            "finish_reason": "stop",
        }
    ],
    "usage": {"prompt_tokens": 9, "completion_tokens": 3, "total_tokens": 12},
}


def _handler(request):
    return httpx.Response(200, json=COMPLETION)


def _expected_trace_tree() -> TraceModel:
    output = {
        "choices": [
            ANY_DICT.containing(
                {
                    "index": 0,
                    "finish_reason": "stop",
                    "message": ANY_DICT.containing(
                        {"role": "assistant", "content": ANSWER}
                    ),
                }
            )
        ]
    }
    return TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input=ANY_DICT.containing({"messages": MESSAGES}),
        output=output,
        tags=["mistral"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_create",
                input=ANY_DICT.containing({"messages": MESSAGES}),
                output=output,
                tags=["mistral"],
                metadata=ANY_DICT,
                usage={
                    "prompt_tokens": 9,
                    "completion_tokens": 3,
                    "total_tokens": 12,
                    "original_usage.prompt_tokens": 9,
                    "original_usage.completion_tokens": 3,
                    "original_usage.total_tokens": 12,
                },
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                model=MODEL,
                provider="mistral",
                source="sdk",
            )
        ],
        source="sdk",
    )


def test_mistral_chat_complete__mock_transport__happyflow(fake_backend):
    with httpx.Client(transport=httpx.MockTransport(_handler)) as http_client:
        client = track_mistral(
            mistralai_imports.Mistral(api_key="fake-api-key", client=http_client)
        )
        response = client.chat.complete(model=MODEL, messages=MESSAGES)
    assert response.choices[0].message.content == ANSWER

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_trace_tree(), fake_backend.trace_trees[0])


def test_mistral_chat_complete_async__mock_transport__happyflow(fake_backend):
    async def async_call():
        async with httpx.AsyncClient(
            transport=httpx.MockTransport(_handler)
        ) as http_client:
            client = track_mistral(
                mistralai_imports.Mistral(
                    api_key="fake-api-key", async_client=http_client
                )
            )
            return await client.chat.complete_async(model=MODEL, messages=MESSAGES)

    response = asyncio.run(async_call())
    assert response.choices[0].message.content == ANSWER

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_trace_tree(), fake_backend.trace_trees[0])
