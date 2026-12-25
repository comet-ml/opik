import json

import httpx
import openai

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations import openai as opik_openai

from ....testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

MODEL = "gemini-3.5-flash"
MESSAGES = [{"role": "user", "content": "Weather in both cities?"}]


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
    wrapped_client = opik_openai.track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_stream_response)),
        )
    )

    stream = wrapped_client.chat.completions.create(
        model=MODEL,
        messages=MESSAGES,
        stream=True,
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    expected_input = {"messages": MESSAGES}
    expected_output = {
        "choices": [
            ANY_DICT.containing(
                {
                    "index": 0,
                    "message": ANY_DICT.containing(
                        {
                            "role": "assistant",
                            "tool_calls": [
                                {
                                    "id": "call_a",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city": "Seattle"}',
                                    },
                                },
                                {
                                    "id": "call_b",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city": "San Francisco"}',
                                    },
                                },
                            ],
                        }
                    ),
                }
            )
        ]
    }
    expected_metadata = ANY_DICT.containing(
        {"created_from": "openai", "type": "openai_chat", "model": MODEL}
    )
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_stream",
        input=expected_input,
        output=expected_output,
        tags=["openai"],
        metadata=expected_metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_stream",
                input=expected_input,
                output=expected_output,
                tags=["openai"],
                metadata=expected_metadata,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                model=MODEL,
                provider="openai",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
