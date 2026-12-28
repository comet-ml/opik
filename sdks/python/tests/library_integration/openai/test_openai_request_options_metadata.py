"""Offline checks that per-call request options are logged without their values.

Every client is built with an ``httpx2.MockTransport``, so no request leaves the
process and no API key is needed.
"""

import json
from typing import Any, Callable, Dict, List

import httpx2
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

from .constants import (
    DECISIONS_INPUT_FOR_TESTS,
    DECISIONS_MODEL_FOR_TESTS,
    DECISIONS_QUESTIONS_FOR_TESTS,
)

FAKE_HEADER_VALUE = "fake-header-value"
FAKE_QUERY_VALUE = "fake-query-value"
INCLUDE = ["message.output_text.logprobs"]

CHAT_COMPLETION = {
    "id": "chatcmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": "gpt-4o-mini",
    "choices": [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "Hi"},
            "finish_reason": "stop",
        }
    ],
    "usage": {"prompt_tokens": 5, "completion_tokens": 1, "total_tokens": 6},
}
CHAT_COMPLETION_CHUNKS = [
    {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": "gpt-4o-mini",
        "choices": [
            {
                "index": 0,
                "delta": {"role": "assistant", "content": "Hi"},
                "finish_reason": "stop",
            }
        ],
    }
]
RESPONSE = {
    "id": "resp_1",
    "object": "response",
    "created_at": 1,
    "status": "completed",
    "model": "gpt-4o-mini",
    "output": [
        {
            "type": "message",
            "id": "msg_1",
            "status": "completed",
            "role": "assistant",
            "content": [{"type": "output_text", "text": "Hi", "annotations": []}],
        }
    ],
    "parallel_tool_calls": True,
    "tool_choice": "auto",
    "tools": [],
    "usage": {
        "input_tokens": 5,
        "input_tokens_details": {"cached_tokens": 0},
        "output_tokens": 1,
        "output_tokens_details": {"reasoning_tokens": 0},
        "total_tokens": 6,
    },
}
RESPONSE_EVENTS = [
    {"type": "response.created", "sequence_number": 0, "response": RESPONSE},
    {"type": "response.completed", "sequence_number": 1, "response": RESPONSE},
]
DECISIONS = {
    "model": DECISIONS_MODEL_FOR_TESTS,
    "answers": [],
    "usage": {
        "input_tokens": 5,
        "input_tokens_details": {"cache_write_tokens": 0, "cached_tokens": 0},
        "output_tokens": 0,
        "output_tokens_details": {"reasoning_tokens": 0},
        "total_tokens": 5,
    },
}
VIDEO = {
    "id": "video_1",
    "object": "video",
    "model": "sora-2",
    "status": "queued",
    "progress": 0,
    "created_at": 1,
    "size": "720x1280",
    "seconds": "4",
}


def _handler(sent_requests: List[httpx2.Request]) -> Callable:
    def handler(request: httpx2.Request) -> httpx2.Response:
        sent_requests.append(request)
        path = request.url.path
        streamed = b'"stream":true' in request.content.replace(b" ", b"")
        if path.endswith("/audio/speech"):
            return httpx2.Response(200, content=b"audio-bytes")
        if path.endswith("/videos"):
            return httpx2.Response(200, json=VIDEO)
        if path.endswith("/decisions"):
            return httpx2.Response(200, json=DECISIONS)
        if path.endswith("/responses"):
            if streamed:
                return _sse(RESPONSE_EVENTS)
            return httpx2.Response(200, json=RESPONSE)
        if streamed:
            return _sse(CHAT_COMPLETION_CHUNKS, done=True)
        return httpx2.Response(200, json=CHAT_COMPLETION)

    return handler


def _sse(events: List[Dict[str, Any]], done: bool = False) -> httpx2.Response:
    body = "".join(f"data: {json.dumps(event)}\n\n" for event in events)
    if done:
        body += "data: [DONE]\n\n"
    return httpx2.Response(
        200, content=body.encode(), headers={"content-type": "text/event-stream"}
    )


def _chat(client: openai.OpenAI, **options: Any) -> None:
    client.chat.completions.create(
        model="gpt-4o-mini",
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        **options,
    )


def _chat_stream(client: openai.OpenAI, **options: Any) -> None:
    stream = client.chat.completions.create(
        model="gpt-4o-mini",
        messages=[{"role": "user", "content": "Hello"}],
        temperature=0.5,
        stream=True,
        **options,
    )
    for _ in stream:
        pass


def _responses(client: openai.OpenAI, **options: Any) -> None:
    client.responses.create(
        model="gpt-4o-mini", input="Hello", include=INCLUDE, **options
    )


def _responses_stream(client: openai.OpenAI, **options: Any) -> None:
    stream = client.responses.create(
        model="gpt-4o-mini", input="Hello", include=INCLUDE, stream=True, **options
    )
    for _ in stream:
        pass


def _decisions(client: openai.OpenAI, **options: Any) -> None:
    client.decisions.create(
        model=DECISIONS_MODEL_FOR_TESTS,
        input=DECISIONS_INPUT_FOR_TESTS,
        questions=DECISIONS_QUESTIONS_FOR_TESTS,
        prompt_cache_key="cache-key-1",
        **options,
    )


def _speech(client: openai.OpenAI, **options: Any) -> None:
    client.audio.speech.create(
        model="gpt-4o-mini-tts", voice="alloy", input="Hello", speed=0.5, **options
    )


def _speech_streaming(client: openai.OpenAI, **options: Any) -> None:
    with client.audio.speech.with_streaming_response.create(
        model="gpt-4o-mini-tts", voice="alloy", input="Hello", **options
    ) as response:
        for _ in response.iter_bytes():
            pass


def _video(client: openai.OpenAI, **options: Any) -> None:
    client.videos.create(model="sora-2", prompt="A cat", seconds="4", **options)


@pytest.mark.parametrize(
    "call,other_field",
    [
        (_chat, ("temperature", 0.5)),
        (_chat_stream, ("temperature", 0.5)),
        (_responses, ("include", INCLUDE)),
        (_responses_stream, ("include", INCLUDE)),
        (_decisions, ("prompt_cache_key", "cache-key-1")),
        (_speech, ("model", "gpt-4o-mini-tts")),
        (_speech_streaming, ("model", "gpt-4o-mini-tts")),
        (_video, ("model", "sora-2")),
    ],
)
def test_track_openai__extra_headers_and_extra_query__values_left_out_of_metadata(
    fake_backend, call, other_field
):
    sent_requests: List[httpx2.Request] = []
    client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            max_retries=0,
            http_client=httpx2.Client(
                transport=httpx2.MockTransport(_handler(sent_requests))
            ),
        )
    )
    extra_headers = {"X-Gateway-Key": FAKE_HEADER_VALUE, "X-Request-Id": "1"}
    extra_query = {"key": FAKE_QUERY_VALUE}

    call(client, extra_headers=extra_headers, extra_query=extra_query)
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    assert metadata["extra_headers"] == {"X-Gateway-Key": "***", "X-Request-Id": "***"}
    assert metadata["extra_query"] == {"key": "***"}
    field_name, field_value = other_field
    assert metadata[field_name] == field_value
    serialized = json.dumps(metadata, default=str)
    assert FAKE_HEADER_VALUE not in serialized
    assert FAKE_QUERY_VALUE not in serialized

    assert sent_requests[0].headers["X-Gateway-Key"] == FAKE_HEADER_VALUE
    assert sent_requests[0].url.params["key"] == FAKE_QUERY_VALUE
    assert extra_headers == {"X-Gateway-Key": FAKE_HEADER_VALUE, "X-Request-Id": "1"}
    assert extra_query == {"key": FAKE_QUERY_VALUE}


FAKE_MCP_TOKEN = "fake-mcp-token"
FAKE_ECHOED_MCP_TOKEN = "fake-echoed-mcp-token"
FAKE_DOMAIN_SECRET = "fake-domain-secret"
FUNCTION_TOOL = {
    "type": "function",
    "name": "sign_in",
    "parameters": {
        "type": "object",
        "properties": {
            "password": {"type": "string"},
            "authorization": {"type": "string"},
            "headers": {"type": "object"},
        },
        "required": ["password", "authorization"],
    },
}


def _tools(mcp_token: str) -> List[Dict[str, Any]]:
    return [
        {
            "type": "mcp",
            "server_label": "docs",
            "server_url": "https://mcp.example.com",
            "require_approval": "never",
            "authorization": mcp_token,
            "headers": {"X-Gateway-Key": FAKE_HEADER_VALUE},
        },
        {
            "type": "code_interpreter",
            "container": {
                "type": "auto",
                "network_policy": {
                    "type": "allowlist",
                    "allowed_domains": ["example.com"],
                    "domain_secrets": [
                        {
                            "domain": "example.com",
                            "name": "TOKEN",
                            "value": FAKE_DOMAIN_SECRET,
                        }
                    ],
                },
            },
        },
        FUNCTION_TOOL,
    ]


@pytest.mark.parametrize("stream", [False, True])
def test_track_openai__responses_with_mcp_tool__connection_options_left_out_of_metadata(
    fake_backend, stream
):
    # The response repeats the request's tools, so both sides are checked.
    echoed_response = {**RESPONSE, "tools": _tools(FAKE_ECHOED_MCP_TOKEN)}

    def handler(request: httpx2.Request) -> httpx2.Response:
        sent_requests.append(request)
        if stream:
            return _sse(
                [
                    {
                        "type": "response.completed",
                        "sequence_number": 0,
                        "response": echoed_response,
                    }
                ]
            )
        return httpx2.Response(200, json=echoed_response)

    sent_requests: List[httpx2.Request] = []
    client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            max_retries=0,
            http_client=httpx2.Client(transport=httpx2.MockTransport(handler)),
        )
    )
    tools = _tools(FAKE_MCP_TOKEN)

    result = client.responses.create(
        model="gpt-4o-mini", input="Hello", tools=tools, stream=stream
    )
    if stream:
        for _ in result:
            pass
    opik.flush_tracker()

    metadata = fake_backend.trace_trees[0].spans[0].metadata
    mcp_tool, code_interpreter_tool, function_tool = metadata["tools"]
    assert "authorization" not in mcp_tool
    assert mcp_tool["headers"] == {"X-Gateway-Key": "***"}
    assert mcp_tool["server_url"] == "https://mcp.example.com"
    assert mcp_tool["server_label"] == "docs"
    network_policy = code_interpreter_tool["container"]["network_policy"]
    assert "domain_secrets" not in network_policy
    assert network_policy["allowed_domains"] == ["example.com"]
    assert function_tool["parameters"] == FUNCTION_TOOL["parameters"]
    serialized = json.dumps(metadata, default=str)
    for value in (
        FAKE_MCP_TOKEN,
        FAKE_ECHOED_MCP_TOKEN,
        FAKE_HEADER_VALUE,
        FAKE_DOMAIN_SECRET,
    ):
        assert value not in serialized

    sent_body = json.loads(sent_requests[0].content)
    assert sent_body["tools"][0]["authorization"] == FAKE_MCP_TOKEN
    assert sent_body["tools"][0]["headers"] == {"X-Gateway-Key": FAKE_HEADER_VALUE}
    assert tools == _tools(FAKE_MCP_TOKEN)
