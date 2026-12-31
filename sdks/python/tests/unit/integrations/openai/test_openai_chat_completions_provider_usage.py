from typing import Any, Dict

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai
from ....testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

MODEL = "some-model"
MESSAGES = [{"role": "user", "content": "Hi"}]

OPENROUTER_USAGE = {
    "prompt_tokens": 12,
    "completion_tokens": 5,
    "total_tokens": 17,
    "cost": 0.000123,
    "is_byok": False,
    "prompt_tokens_details": {"cached_tokens": 0},
    "completion_tokens_details": {"reasoning_tokens": 0},
}

GROQ_USAGE = {
    "prompt_tokens": 12,
    "completion_tokens": 5,
    "total_tokens": 17,
    "queue_time": 0.021,
    "prompt_time": 0.003,
    "completion_time": 0.01,
    "total_time": 0.013,
}

KIMI_USAGE = {
    "prompt_tokens": 12,
    "completion_tokens": 5,
    "total_tokens": 17,
    "prompt_tokens_details": {"cached_tokens": 0},
}

QWEN_USAGE = {
    "prompt_tokens": 12,
    "completion_tokens": 5,
    "total_tokens": 17,
    "prompt_tokens_details": {"cached_tokens": 0},
}

LOGGED_TOKEN_USAGE = {
    "prompt_tokens": 12,
    "completion_tokens": 5,
    "total_tokens": 17,
    "original_usage.prompt_tokens": 12,
    "original_usage.completion_tokens": 5,
    "original_usage.total_tokens": 17,
}


def _chat_completion_payload(usage: Dict[str, Any]) -> Dict[str, Any]:
    return {
        "id": "chatcmpl-123",
        "object": "chat.completion",
        "created": 1,
        "model": MODEL,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello"},
                "finish_reason": "stop",
            }
        ],
        "usage": usage,
    }


def _client(base_url: str, usage: Dict[str, Any]) -> openai.OpenAI:
    transport = httpx.MockTransport(
        lambda request: httpx.Response(200, json=_chat_completion_payload(usage))
    )
    return openai.OpenAI(
        api_key="fake-api-key",
        base_url=base_url,
        http_client=httpx.Client(transport=transport),
    )


@pytest.mark.parametrize(
    "base_url, usage, expected_provider, expected_usage",
    [
        (
            "https://openrouter.ai/api/v1",
            OPENROUTER_USAGE,
            "openrouter.ai",
            {
                **LOGGED_TOKEN_USAGE,
                "original_usage.prompt_tokens_details.cached_tokens": 0,
                "original_usage.completion_tokens_details.reasoning_tokens": 0,
            },
        ),
        (
            "https://api.groq.com/openai/v1",
            GROQ_USAGE,
            "api.groq.com",
            LOGGED_TOKEN_USAGE,
        ),
        (
            "https://api.moonshot.ai/v1",
            KIMI_USAGE,
            "api.moonshot.ai",
            {
                **LOGGED_TOKEN_USAGE,
                "original_usage.prompt_tokens_details.cached_tokens": 0,
            },
        ),
        (
            "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
            QWEN_USAGE,
            "dashscope-intl.aliyuncs.com",
            {
                **LOGGED_TOKEN_USAGE,
                "original_usage.prompt_tokens_details.cached_tokens": 0,
            },
        ),
    ],
    ids=["openrouter", "groq", "kimi", "qwen-dashscope"],
)
def test_openai_chat_completions_create__provider_adds_float_usage_fields__only_token_counts_logged_as_usage(
    fake_backend, base_url, usage, expected_provider, expected_usage
):
    wrapped_client = track_openai(openai_client=_client(base_url=base_url, usage=usage))

    wrapped_client.chat.completions.create(model=MODEL, messages=MESSAGES)

    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input={"messages": MESSAGES},
        output={"choices": ANY_BUT_NONE},
        tags=["openai"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_create",
                input={"messages": MESSAGES},
                output={"choices": ANY_BUT_NONE},
                tags=["openai"],
                metadata=ANY_DICT,
                usage=expected_usage,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                model=MODEL,
                provider=expected_provider,
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
