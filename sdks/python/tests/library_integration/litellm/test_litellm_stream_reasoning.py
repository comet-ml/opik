"""A streamed LiteLLM completion keeps the model's reasoning in the span output.

LiteLLM normalises provider reasoning (e.g. DeepSeek, Anthropic thinking,
Gemini) to `reasoning_content` deltas; a non-streamed response message carries
the joined text, so the aggregated streamed output should too.

Runs offline: `mock_response` makes LiteLLM build a real `CustomStreamWrapper`
over a canned response, and `fake_backend` captures what Opik would log. These
tests do not need an OpenAI key, so unlike the rest of this directory they carry
no `ensure_openai_configured` marker.
"""

import litellm
import pytest
from litellm.types.utils import Choices, Message, ModelResponse

import opik
from opik.integrations.litellm import track_completion

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)
from . import constants

MODEL_FOR_TESTS = constants.MODEL_FOR_TESTS
MESSAGES = [{"role": "user", "content": "What is 6 times 7?"}]
REASONING = "6 times 7 is 42."
ANSWER = "42"


def _mock_response_with_reasoning():
    return ModelResponse(
        choices=[
            Choices(
                index=0,
                finish_reason="stop",
                message=Message(
                    role="assistant",
                    content=ANSWER,
                    reasoning_content=REASONING,
                ),
            )
        ]
    )


def _expected_trace_tree(name):
    expected_output = {
        "choices": [
            {
                "index": 0,
                "finish_reason": "stop",
                "message": ANY_DICT.containing(
                    {
                        "role": "assistant",
                        "content": ANSWER,
                        "reasoning_content": REASONING,
                    }
                ),
            }
        ]
    }
    return TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input={"messages": MESSAGES},
        output=expected_output,
        tags=["litellm"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name=name,
                input={"messages": MESSAGES},
                output=expected_output,
                tags=["litellm"],
                metadata=ANY_DICT,
                usage=None,
                total_cost=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                model=ANY_BUT_NONE,
                provider="openai",
                source="sdk",
            )
        ],
        source="sdk",
    )


def test_litellm_completion_stream__reasoning_content__kept_in_span_output(
    fake_backend,
):
    stream = track_completion()(litellm.completion)(
        model=MODEL_FOR_TESTS,
        messages=MESSAGES,
        stream=True,
        mock_response=_mock_response_with_reasoning(),
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_trace_tree("completion"), fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_litellm_acompletion_stream__reasoning_content__kept_in_span_output(
    fake_backend,
):
    stream = await track_completion()(litellm.acompletion)(
        model=MODEL_FOR_TESTS,
        messages=MESSAGES,
        stream=True,
        mock_response=_mock_response_with_reasoning(),
    )
    async for _ in stream:
        pass

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    assert_equal(_expected_trace_tree("acompletion"), fake_backend.trace_trees[0])
