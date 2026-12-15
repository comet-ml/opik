import aisuite
import pytest
from aisuite.framework import ChatCompletionResponse
from aisuite.framework.message import (
    ChatCompletionMessageToolCall,
    CompletionUsage,
    Function,
    Message,
)

import opik
from opik.integrations.aisuite import track_aisuite

from ... import llm_constants
from ...testlib import ANY_BUT_NONE, SpanModel, TraceModel, assert_equal


class _FakeProvider:
    """Returns what aisuite's non-OpenAI providers build for a tool-use reply."""

    def __init__(self, usage):
        self._usage = usage

    def chat_completions_create(self, model, messages, **kwargs):
        response = ChatCompletionResponse()
        response.choices[0].finish_reason = "tool_calls"
        response.choices[0].message = Message(
            role="assistant",
            content=None,
            tool_calls=[
                ChatCompletionMessageToolCall(
                    id="toolu_1",
                    type="function",
                    function=Function(
                        name="get_weather", arguments='{"city": "Paris"}'
                    ),
                )
            ],
        )
        response.usage = self._usage
        return response


@pytest.mark.parametrize(
    "usage",
    [
        CompletionUsage(prompt_tokens=12, completion_tokens=5, total_tokens=17),
        # aisuite's Cohere provider sets usage as a plain dict
        {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17},
    ],
    ids=["completion_usage", "dict"],
)
def test_aisuite_non_openai_provider__tool_calls_and_usage_logged(fake_backend, usage):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeProvider(usage)
    wrapped_client = track_aisuite(client)

    messages = [{"role": "user", "content": "What's the weather in Paris?"}]
    wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=messages,
    )

    opik.flush_tracker()

    expected_output = {
        "choices": [
            {
                "message": {
                    "content": None,
                    "reasoning_content": None,
                    "tool_calls": [
                        {
                            "id": "toolu_1",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city": "Paris"}',
                            },
                        }
                    ],
                    "role": "assistant",
                    "refusal": None,
                },
                "finish_reason": "tool_calls",
            }
        ]
    }
    expected_usage = {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17}
    expected_metadata = {
        "model": llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        "created_from": "aisuite",
        "type": "aisuite_chat",
    }

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input={"messages": messages},
        output=expected_output,
        tags=["aisuite"],
        metadata=expected_metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_create",
                input={"messages": messages},
                output=expected_output,
                tags=["aisuite"],
                metadata={**expected_metadata, "usage": expected_usage},
                usage={
                    **expected_usage,
                    "original_usage.prompt_tokens": 12,
                    "original_usage.completion_tokens": 5,
                    "original_usage.total_tokens": 17,
                },
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                model=llm_constants.ANTHROPIC_CLAUDE_HAIKU,
                provider="anthropic",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
