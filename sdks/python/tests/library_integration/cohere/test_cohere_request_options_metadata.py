import json

import cohere
import httpx

import opik
from opik.integrations.cohere import track_cohere

RESPONSE = {
    "id": "c1",
    "finish_reason": "COMPLETE",
    "message": {"role": "assistant", "content": [{"type": "text", "text": "Hi"}]},
    "usage": {"tokens": {"input_tokens": 5, "output_tokens": 1}},
}


def test_cohere_chat__request_options_headers_and_query__values_left_out_of_metadata(
    fake_backend,
):
    sent_requests = []

    def handler(request):
        sent_requests.append(request)
        return httpx.Response(200, json=RESPONSE)

    client = track_cohere(
        cohere.ClientV2(
            api_key="fake-api-key",
            httpx_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )
    request_options = {
        "additional_headers": {"X-Gateway-Key": "fake-header-value"},
        "additional_query_parameters": {"key": "fake-query-value"},
        "max_retries": 0,
    }

    client.chat(
        model="command-a-03-2025",
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        request_options=request_options,
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["request_options"] == {
        "additional_headers": {"X-Gateway-Key": "***"},
        "additional_query_parameters": {"key": "***"},
        "max_retries": 0,
    }
    assert metadata["temperature"] == 0.5
    assert "fake-" not in json.dumps(metadata, default=str)
    assert sent_requests[0].headers["X-Gateway-Key"] == "fake-header-value"
    assert sent_requests[0].url.params["key"] == "fake-query-value"
    assert request_options["additional_headers"] == {
        "X-Gateway-Key": "fake-header-value"
    }
    assert request_options["additional_query_parameters"] == {"key": "fake-query-value"}
