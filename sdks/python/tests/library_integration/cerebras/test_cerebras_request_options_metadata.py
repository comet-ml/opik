import json

import cerebras.cloud.sdk as cerebras

try:
    # cerebras_cloud_sdk>=2 is built on httpx2
    import httpx2 as httpx
except ImportError:
    import httpx

import opik
from opik.integrations.cerebras import track_cerebras

COMPLETION = {
    "id": "chatcmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": "llama3.1-8b",
    "choices": [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "Hi"},
            "finish_reason": "stop",
        }
    ],
    "usage": {"prompt_tokens": 5, "completion_tokens": 1, "total_tokens": 6},
}


def test_cerebras_chat_completions_create__extra_headers_and_extra_query__values_left_out_of_metadata(
    fake_backend,
):
    sent_requests = []

    def handler(request):
        sent_requests.append(request)
        return httpx.Response(200, json=COMPLETION)

    client = track_cerebras(
        cerebras.Cerebras(
            api_key="fake-api-key",
            warm_tcp_connection=False,
            http_client=cerebras.DefaultHttpxClient(
                transport=httpx.MockTransport(handler)
            ),
        )
    )
    extra_headers = {"X-Gateway-Key": "fake-header-value"}
    extra_query = {"key": "fake-query-value"}

    client.chat.completions.create(
        model="llama3.1-8b",
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        extra_headers=extra_headers,
        extra_query=extra_query,
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["extra_headers"] == {"X-Gateway-Key": "***"}
    assert metadata["extra_query"] == {"key": "***"}
    assert metadata["temperature"] == 0.5
    assert "fake-" not in json.dumps(metadata, default=str)
    assert sent_requests[0].headers["X-Gateway-Key"] == "fake-header-value"
    assert sent_requests[0].url.params["key"] == "fake-query-value"
    assert extra_headers == {"X-Gateway-Key": "fake-header-value"}
    assert extra_query == {"key": "fake-query-value"}
