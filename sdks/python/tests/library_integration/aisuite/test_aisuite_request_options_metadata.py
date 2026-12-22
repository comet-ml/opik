import json

import aisuite
from aisuite.framework import ChatCompletionResponse

import opik
from opik.integrations.aisuite import track_aisuite

from ... import llm_constants


class _RecordingProvider:
    def __init__(self):
        self.calls = []

    def chat_completions_create(self, model, messages, **kwargs):
        self.calls.append(kwargs)
        response = ChatCompletionResponse()
        response.choices[0].message.content = "Hi"
        return response


def test_aisuite_chat_completions_create__extra_headers__values_left_out_of_metadata(
    fake_backend,
):
    provider = _RecordingProvider()
    client = aisuite.Client()
    client.providers["anthropic"] = provider
    wrapped_client = track_aisuite(client)
    extra_headers = {"X-Gateway-Key": "fake-header-value"}

    wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        extra_headers=extra_headers,
    )
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["extra_headers"] == {"X-Gateway-Key": "***"}
    assert metadata["temperature"] == 0.5
    assert "fake-header-value" not in json.dumps(metadata, default=str)
    assert provider.calls[0]["extra_headers"] == {"X-Gateway-Key": "fake-header-value"}
    assert extra_headers == {"X-Gateway-Key": "fake-header-value"}
