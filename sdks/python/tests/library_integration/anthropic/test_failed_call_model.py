import anthropic
import httpx2 as httpx
import pytest

import opik
from opik.integrations.anthropic import track_anthropic

MODEL = "claude-sonnet-4-5"
MESSAGES = [{"role": "user", "content": "hi"}]
ERROR = {"type": "error", "error": {"type": "api_error", "message": "boom"}}


def _client(handler):
    return anthropic.Anthropic(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.Client(transport=httpx.MockTransport(handler)),
    )


def _sse_error(request):
    body = 'event: error\ndata: {"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}}\n\n'
    return httpx.Response(200, text=body, headers={"content-type": "text/event-stream"})


def test_anthropic_messages_create__api_error__span_has_requested_model(fake_backend):
    client = track_anthropic(_client(lambda request: httpx.Response(500, json=ERROR)))

    with pytest.raises(anthropic.APIStatusError):
        client.messages.create(model=MODEL, max_tokens=5, messages=MESSAGES)
    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    assert span.error_info is not None
    assert span.model == MODEL


def test_anthropic_messages_create__stream_fails_before_first_event__span_has_requested_model(
    fake_backend,
):
    client = track_anthropic(_client(_sse_error))

    stream = client.messages.create(
        model=MODEL, max_tokens=5, messages=MESSAGES, stream=True
    )
    with pytest.raises(anthropic.APIStatusError):
        for _ in stream:
            pass
    opik.flush_tracker()

    assert fake_backend.trace_trees[0].spans[0].model == MODEL
