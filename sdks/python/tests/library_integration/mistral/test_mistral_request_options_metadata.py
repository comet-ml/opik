import json

import httpx

import opik
from opik.integrations.mistral import track_mistral
from opik.integrations.mistral.mistralai_imports import Mistral

COMPLETION = {
    "id": "cmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": "mistral-small-latest",
    "choices": [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "Hi"},
            "finish_reason": "stop",
        }
    ],
    "usage": {"prompt_tokens": 5, "completion_tokens": 1, "total_tokens": 6},
}


def test_mistral_chat_complete__http_headers__values_left_out_of_metadata(
    fake_backend,
):
    sent_requests = []

    def handler(request):
        sent_requests.append(request)
        return httpx.Response(200, json=COMPLETION)

    client = track_mistral(
        Mistral(
            api_key="fake-api-key",
            client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )
    http_headers = {"X-Gateway-Key": "fake-header-value"}

    client.chat.complete(
        model="mistral-small-latest",
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        http_headers=http_headers,
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["http_headers"] == {"X-Gateway-Key": "***"}
    assert metadata["temperature"] == 0.5
    assert "fake-header-value" not in json.dumps(metadata, default=str)
    assert sent_requests[0].headers["X-Gateway-Key"] == "fake-header-value"
    assert http_headers == {"X-Gateway-Key": "fake-header-value"}
