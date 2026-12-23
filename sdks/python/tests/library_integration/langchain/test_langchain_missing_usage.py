"""LLM runs whose response carries no usage, with an earlier reply in the history.

The earlier AIMessage keeps the usage_metadata of its own call, so the tokens must
not be logged again on the span of the later call.
"""

import json
from typing import Any, Dict

import httpx
import pytest
from langchain_core.messages import AIMessage, HumanMessage
from langchain_openai import ChatOpenAI

from opik.integrations.langchain import OpikTracer
from opik.integrations.langchain.provider_usage_extractors import usage_extractor
from ...testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

MODEL = "my-model"
PREVIOUS_TURN_USAGE = {"input_tokens": 1000, "output_tokens": 500, "total_tokens": 1500}


def _response_without_usage(request: httpx.Request) -> httpx.Response:
    message = {"role": "assistant", "content": "Paris"}
    body = {"id": "chatcmpl-mock", "created": 1, "model": MODEL}
    if not json.loads(request.content).get("stream"):
        choice = {"index": 0, "message": message, "finish_reason": "stop"}
        return httpx.Response(
            200, json={**body, "object": "chat.completion", "choices": [choice]}
        )

    choice = {"index": 0, "delta": message, "finish_reason": "stop"}
    chunk = {**body, "object": "chat.completion.chunk", "choices": [choice]}
    return httpx.Response(
        200,
        text=f"data: {json.dumps(chunk)}\n\ndata: [DONE]\n\n",
        headers={"content-type": "text/event-stream"},
    )


@pytest.mark.parametrize("stream", [False, True], ids=["invoke", "stream"])
def test_langchain__response_without_usage__previous_turn_usage_is_not_logged(
    fake_backend, stream
):
    llm = ChatOpenAI(
        model=MODEL,
        base_url="http://vllm.local:8000/v1",
        api_key="sk-anything",
        http_client=httpx.Client(
            transport=httpx.MockTransport(_response_without_usage)
        ),
    )
    messages = [
        HumanMessage("What is the capital of Germany?"),
        AIMessage("Berlin", usage_metadata=PREVIOUS_TURN_USAGE),
        HumanMessage("And of France?"),
    ]
    callback = OpikTracer()

    if stream:
        list(llm.stream(messages, config={"callbacks": [callback]}))
    else:
        llm.invoke(messages, config={"callbacks": [callback]})
    callback.flush()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="ChatOpenAI",
        input=ANY_BUT_NONE,
        output=ANY_BUT_NONE,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="ChatOpenAI",
                input=ANY_BUT_NONE,
                output=ANY_BUT_NONE,
                metadata=ANY_DICT,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                usage=None,
                model=MODEL,
                provider=ANY_BUT_NONE,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize(
    "provider_fields",
    [
        pytest.param(
            {"serialized": {"kwargs": {"anthropic_api_key": "fixture-value"}}},
            id="anthropic",
        ),
        pytest.param(
            {"serialized": {"kwargs": {"groq_api_key": "fixture-value"}}}, id="groq"
        ),
        pytest.param({"serialized": {"id": ["ChatBedrockConverse"]}}, id="bedrock"),
        pytest.param(
            {"serialized": {}, "extra": {"metadata": {"ls_provider": "google_genai"}}},
            id="google_genai",
        ),
        pytest.param(
            {
                "serialized": {},
                "extra": {"metadata": {"ls_provider": "google_vertexai"}},
            },
            id="google_vertexai",
        ),
    ],
)
def test_try_extract_provider_usage_data__usage_only_in_inputs__usage_is_none(
    provider_fields: Dict[str, Any],
):
    previous_reply = {"kwargs": {"usage_metadata": PREVIOUS_TURN_USAGE}}
    run_dict = {
        **provider_fields,
        "inputs": {"messages": [[previous_reply]]},
        "outputs": {"generations": [[{"message": {"kwargs": {"content": "Paris"}}}]]},
    }

    usage_info = usage_extractor.try_extract_provider_usage_data(run_dict)

    assert usage_info is not None
    assert usage_info.usage is None
