import httpx
import pytest

try:
    from mistralai.client import Mistral
except ImportError:  # mistralai 1.x
    from mistralai import Mistral  # type: ignore[no-redef]

import opik
from opik.integrations.mistral import track_mistral
from opik.types import LLMProvider

MODEL = "mistral-small-latest"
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


def _assert_span(fake_backend):
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.type == "llm"
    assert llm_span.model == MODEL
    assert llm_span.provider == LLMProvider.MISTRALAI.value
    assert llm_span.output["choices"][0]["message"]["content"] == ANSWER
    assert llm_span.usage["prompt_tokens"] == 9
    assert llm_span.usage["completion_tokens"] == 3


def test_mistral_chat_complete__mocked_api__span_has_output_and_usage(
    fake_backend,
):
    with httpx.Client(transport=httpx.MockTransport(_handler)) as http_client:
        wrapped_client = track_mistral(
            Mistral(api_key="fake-api-key", client=http_client)
        )
        response = wrapped_client.chat.complete(model=MODEL, messages=MESSAGES)
    assert response.choices[0].message.content == ANSWER

    opik.flush_tracker()
    _assert_span(fake_backend)


@pytest.mark.asyncio
async def test_mistral_chat_complete_async__mocked_api__span_has_output_and_usage(
    fake_backend,
):
    async with httpx.AsyncClient(
        transport=httpx.MockTransport(_handler)
    ) as http_client:
        wrapped_client = track_mistral(
            Mistral(api_key="fake-api-key", async_client=http_client)
        )
        response = await wrapped_client.chat.complete_async(
            model=MODEL, messages=MESSAGES
        )
    assert response.choices[0].message.content == ANSWER

    opik.flush_tracker()
    _assert_span(fake_backend)
