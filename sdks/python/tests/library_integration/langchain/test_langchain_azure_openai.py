"""Token usage for Azure OpenAI chat models, whichever way they sign in.

The tests drive the real ``langchain_openai`` + ``openai`` stack through a
mocked HTTP transport: real request/response parsing, but no network and no
spend.
"""

import httpx
import pytest
from langchain_openai import AzureChatOpenAI

from opik import LLMProvider
from opik.integrations.langchain import OpikTracer

DEPLOYMENT_NAME = "my-deployment"
MODEL_NAME = "gpt-4o-2024-08-06"


def _azure_response(request: httpx.Request) -> httpx.Response:
    body = {
        "id": "chatcmpl-mock",
        "object": "chat.completion",
        "created": 1,
        "model": MODEL_NAME,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "Paris is the capital of France.",
                },
                "finish_reason": "stop",
            }
        ],
        "usage": {"prompt_tokens": 10, "completion_tokens": 20, "total_tokens": 30},
    }
    return httpx.Response(200, json=body)


@pytest.fixture(autouse=True)
def no_api_key_in_environment(monkeypatch: pytest.MonkeyPatch) -> None:
    # AzureChatOpenAI reads these when it gets no api_key, which would turn the
    # Microsoft Entra ID cases into API key ones.
    monkeypatch.delenv("AZURE_OPENAI_API_KEY", raising=False)
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)


@pytest.mark.parametrize(
    "credentials",
    [
        pytest.param({"api_key": "fixture-value"}, id="api_key"),
        pytest.param({"azure_ad_token": "fixture-value"}, id="entra_id_token"),
        pytest.param(
            {"azure_ad_token_provider": lambda: "fixture-value"},
            id="entra_id_token_provider",
        ),
    ],
)
def test_langchain__azure_openai__usage_model_and_provider_recorded_on_span(
    fake_backend, credentials
):
    chat_model = AzureChatOpenAI(
        azure_endpoint="https://my-resource.openai.azure.com",
        azure_deployment=DEPLOYMENT_NAME,
        api_version="2024-10-21",
        http_client=httpx.Client(transport=httpx.MockTransport(_azure_response)),
        **credentials,
    )
    callback = OpikTracer()

    chat_model.invoke(
        "What is the capital of France?", config={"callbacks": [callback]}
    )
    callback.flush()

    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.usage is not None
    assert llm_span.usage["prompt_tokens"] == 10
    assert llm_span.usage["completion_tokens"] == 20
    assert llm_span.usage["total_tokens"] == 30
    assert llm_span.model == MODEL_NAME
    assert llm_span.provider == LLMProvider.OPENAI
