import os

import openai
import pytest

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.openai import track_openai

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_LIST,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)

PROVIDERS = [
    pytest.param(
        "https://api.moonshot.ai/v1",
        "kimi-k2.5",
        "MOONSHOT_API_KEY",
        "api.moonshot.ai",
        marks=pytest.mark.skipif(
            not os.environ.get("MOONSHOT_API_KEY"),
            reason="MOONSHOT_API_KEY is not set",
        ),
        id="kimi",
    ),
    pytest.param(
        "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        "qwen-plus",
        "DASHSCOPE_API_KEY",
        "dashscope-intl.aliyuncs.com",
        marks=pytest.mark.skipif(
            not os.environ.get("DASHSCOPE_API_KEY"),
            reason="DASHSCOPE_API_KEY is not set",
        ),
        id="qwen-dashscope",
    ),
]


@pytest.mark.parametrize(
    "base_url, model, api_key_env, expected_provider",
    PROVIDERS,
)
def test_openai_compatible_chat_completions_create__real_api__tracked_correctly(
    fake_backend, base_url, model, api_key_env, expected_provider
):
    client = openai.OpenAI(api_key=os.environ[api_key_env], base_url=base_url)
    wrapped_client = track_openai(client)

    messages = [{"role": "user", "content": "Say the word 'hello' and nothing else."}]
    wrapped_client.chat.completions.create(
        model=model,
        messages=messages,
        max_tokens=16,
    )

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input={"messages": messages},
        output=ANY_DICT.containing({"choices": ANY_LIST}),
        tags=["openai"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="chat_completion_create",
                input={"messages": messages},
                output=ANY_DICT.containing({"choices": ANY_LIST}),
                tags=["openai"],
                metadata=ANY_DICT,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                type="llm",
                usage=ANY_DICT.containing(
                    {
                        "prompt_tokens": ANY_BUT_NONE,
                        "completion_tokens": ANY_BUT_NONE,
                        "total_tokens": ANY_BUT_NONE,
                    }
                ),
                model=ANY_STRING.starting_with(model),
                provider=expected_provider,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
