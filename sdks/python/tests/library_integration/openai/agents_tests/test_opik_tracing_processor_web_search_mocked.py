from typing import Any, Dict, Optional

import httpx2
import openai
import pytest
from agents import (
    Agent,
    OpenAIResponsesModel,
    Runner,
    WebSearchTool,
    set_trace_processors,
)

import opik
from opik.integrations.openai.agents import OpikTracingProcessor

from ..constants import MODEL_FOR_TESTS

MESSAGE = {
    "id": "msg_1",
    "type": "message",
    "role": "assistant",
    "status": "completed",
    "content": [{"type": "output_text", "text": "Sunny.", "annotations": []}],
}


def _web_search_call(index: int, action: Dict[str, Any]) -> Dict[str, Any]:
    return {
        "id": f"ws_{index}",
        "type": "web_search_call",
        "status": "completed",
        "action": action,
    }


def _response(web_search_num_requests: Optional[int]) -> Dict[str, Any]:
    response = {
        "id": "resp_1",
        "object": "response",
        "created_at": 1_700_000_000,
        "model": MODEL_FOR_TESTS,
        "status": "completed",
        "output": [
            _web_search_call(1, {"type": "search", "query": "weather in Paris"}),
            _web_search_call(2, {"type": "open_page", "url": "https://example.com"}),
            _web_search_call(3, {"type": "search", "query": "Paris forecast"}),
            MESSAGE,
        ],
        "parallel_tool_calls": True,
        "tool_choice": "auto",
        "tools": [{"type": "web_search"}],
        "usage": {
            "input_tokens": 100,
            "input_tokens_details": {"cached_tokens": 0},
            "output_tokens": 50,
            "output_tokens_details": {"reasoning_tokens": 0},
            "total_tokens": 150,
        },
    }
    if web_search_num_requests is not None:
        response["tool_usage"] = {
            "web_search": {"num_requests": web_search_num_requests}
        }
    return response


def _model(body: Dict[str, Any]) -> OpenAIResponsesModel:
    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, json=body)

    client = openai.AsyncOpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx2.AsyncClient(transport=httpx2.MockTransport(handler)),
    )
    return OpenAIResponsesModel(model=MODEL_FOR_TESTS, openai_client=client)


@pytest.mark.parametrize(
    "web_search_num_requests, expected_web_search_requests",
    [
        pytest.param(1, 1, id="tool-usage-wins-over-output-items"),
        pytest.param(None, 2, id="only-search-actions-counted"),
    ],
)
def test_opik_tracing_processor__response_with_web_searches__billable_count_logged_in_usage(
    fake_backend, web_search_num_requests, expected_web_search_requests
):
    set_trace_processors(processors=[OpikTracingProcessor()])
    agent = Agent(
        name="Assistant",
        instructions="You are a helpful assistant",
        model=_model(_response(web_search_num_requests)),
        tools=[WebSearchTool()],
    )

    Runner.run_sync(agent, "Weather in Paris?")

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    response_spans = [
        span
        for span in _iter_spans(fake_backend.trace_trees[0].spans)
        if span.name == "Response"
    ]
    assert len(response_spans) == 1
    assert (
        response_spans[0].usage["original_usage.web_search_requests"]
        == expected_web_search_requests
    )


def _iter_spans(spans):
    for span in spans:
        yield span
        yield from _iter_spans(span.spans)
