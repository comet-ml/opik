import json

import httpx
import openai

import opik
from opik.integrations.openai import track_openai

MODEL = "gemini-3.5-flash"


def _tool_call_chunk(call_id, name, arguments):
    # No `index`, as Gemini's OpenAI-compatible endpoint streams tool calls.
    return {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": MODEL,
        "choices": [
            {
                "index": 0,
                "finish_reason": None,
                "delta": {
                    "role": "assistant",
                    "tool_calls": [
                        {
                            "id": call_id,
                            "type": "function",
                            "function": {"name": name, "arguments": arguments},
                        }
                    ],
                },
            }
        ],
    }


def _stream_response(request: httpx.Request) -> httpx.Response:
    chunks = [
        _tool_call_chunk("call_a", "get_weather", '{"city": "Seattle"}'),
        _tool_call_chunk("call_b", "get_weather", '{"city": "San Francisco"}'),
    ]
    body = "".join(f"data: {json.dumps(chunk)}\n\n" for chunk in chunks)
    body += "data: [DONE]\n\n"
    return httpx.Response(
        200, headers={"content-type": "text/event-stream"}, content=body.encode()
    )


def test_openai_client_chat_completions_create__streamed_tool_calls_without_index__span_keeps_every_call(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_stream_response)),
        )
    )

    stream = wrapped_client.chat.completions.create(
        model=MODEL,
        messages=[{"role": "user", "content": "Weather in both cities?"}],
        stream=True,
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.output["choices"][0]["message"]["tool_calls"] == [
        {
            "id": "call_a",
            "type": "function",
            "function": {"name": "get_weather", "arguments": '{"city": "Seattle"}'},
        },
        {
            "id": "call_b",
            "type": "function",
            "function": {
                "name": "get_weather",
                "arguments": '{"city": "San Francisco"}',
            },
        },
    ]
