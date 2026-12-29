import asyncio
import json
from typing import Any, Callable, Dict, List, Optional

import httpx2
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

from .constants import MODEL_FOR_TESTS

USAGE = {
    "input_tokens": 100,
    "input_tokens_details": {"cached_tokens": 0},
    "output_tokens": 50,
    "output_tokens_details": {"reasoning_tokens": 0},
    "total_tokens": 150,
}

USAGE_LOGGED = {
    "prompt_tokens": 100,
    "completion_tokens": 50,
    "total_tokens": 150,
    "original_usage.input_tokens": 100,
    "original_usage.input_tokens_details.cached_tokens": 0,
    "original_usage.output_tokens": 50,
    "original_usage.output_tokens_details.reasoning_tokens": 0,
    "original_usage.total_tokens": 150,
}

MESSAGE = {
    "id": "msg_1",
    "type": "message",
    "role": "assistant",
    "status": "completed",
    "content": [{"type": "output_text", "text": "Sunny.", "annotations": []}],
}

FUNCTION_CALL = {
    "id": "fc_1",
    "type": "function_call",
    "call_id": "call_1",
    "name": "get_weather",
    "arguments": "{}",
    "status": "completed",
}

WEB_SEARCH_ACTIONS = {
    "search": {"type": "search", "query": "weather in Paris"},
    "open_page": {"type": "open_page", "url": "https://example.com"},
    "find_in_page": {
        "type": "find_in_page",
        "url": "https://example.com",
        "pattern": "Paris",
    },
}


def _web_search_call(index: int, action_type: str = "search") -> Dict[str, Any]:
    return {
        "id": f"ws_{index}",
        "type": "web_search_call",
        "status": "completed",
        "action": WEB_SEARCH_ACTIONS[action_type],
    }


def _response(
    output: List[Dict[str, Any]], web_search_num_requests: Optional[int] = None
) -> Dict[str, Any]:
    response = {
        "id": "resp_1",
        "object": "response",
        "created_at": 1_700_000_000,
        "model": MODEL_FOR_TESTS,
        "status": "completed",
        "output": output,
        "parallel_tool_calls": True,
        "tool_choice": "auto",
        "tools": [{"type": "web_search"}],
        "usage": USAGE,
    }
    if web_search_num_requests is not None:
        response["tool_usage"] = {
            "web_search": {"num_requests": web_search_num_requests}
        }
    return response


def _usage_logged(web_search_requests: int) -> Dict[str, int]:
    if web_search_requests == 0:
        return USAGE_LOGGED
    return {**USAGE_LOGGED, "original_usage.web_search_requests": web_search_requests}


def _json_handler(body: Dict[str, Any]) -> Callable[[httpx2.Request], httpx2.Response]:
    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, json=body)

    return handler


def _stream_handler(
    response: Dict[str, Any],
) -> Callable[[httpx2.Request], httpx2.Response]:
    events = [
        {
            "type": "response.created",
            "sequence_number": 0,
            "response": {**response, "status": "in_progress", "output": []},
        },
        {"type": "response.completed", "sequence_number": 1, "response": response},
    ]
    body = "".join(
        f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events
    ).encode()

    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(
            200, content=body, headers={"content-type": "text/event-stream"}
        )

    return handler


def _client(
    handler: Callable[[httpx2.Request], httpx2.Response],
    client_class: Any = openai.OpenAI,
    http_client_class: Any = httpx2.Client,
) -> Any:
    return client_class(
        api_key="fake-api-key",
        max_retries=0,
        http_client=http_client_class(transport=httpx2.MockTransport(handler)),
    )


def _logged_usage(fake_backend) -> Dict[str, int]:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    return fake_backend.trace_trees[0].spans[0].usage


@pytest.mark.parametrize(
    "response_body, expected_web_search_requests",
    [
        pytest.param(
            _response([_web_search_call(1), _web_search_call(2), MESSAGE]),
            2,
            id="searches",
        ),
        pytest.param(
            _response(
                [
                    _web_search_call(1),
                    _web_search_call(2, "open_page"),
                    _web_search_call(3, "find_in_page"),
                    MESSAGE,
                ]
            ),
            1,
            id="search-open-page-and-find-in-page",
        ),
        pytest.param(
            _response(
                [
                    _web_search_call(1, "open_page"),
                    _web_search_call(2, "find_in_page"),
                    MESSAGE,
                ]
            ),
            0,
            id="open-page-and-find-in-page-only",
        ),
        pytest.param(
            _response([FUNCTION_CALL, _web_search_call(1), MESSAGE]),
            1,
            id="function-call-next-to-search",
        ),
        pytest.param(_response([MESSAGE]), 0, id="no-searches"),
        pytest.param(
            _response(
                [_web_search_call(1), _web_search_call(2), MESSAGE],
                web_search_num_requests=1,
            ),
            1,
            id="tool-usage-wins-over-output-items",
        ),
        pytest.param(
            _response([_web_search_call(1), MESSAGE], web_search_num_requests=0),
            0,
            id="tool-usage-zero",
        ),
    ],
)
def test_openai_responses_create__web_search_calls__billable_count_logged_in_usage(
    fake_backend, response_body, expected_web_search_requests
):
    client = track_openai(_client(_json_handler(response_body)))

    client.responses.create(model=MODEL_FOR_TESTS, input="Weather in Paris?")

    assert _logged_usage(fake_backend) == _usage_logged(expected_web_search_requests)


def test_openai_responses_create__stream_with_tool_usage__counted_from_completed_response(
    fake_backend,
):
    response = _response(
        [_web_search_call(1), _web_search_call(2), MESSAGE],
        web_search_num_requests=1,
    )
    client = track_openai(_client(_stream_handler(response)))

    stream = client.responses.create(
        model=MODEL_FOR_TESTS, input="Weather in Paris?", stream=True
    )
    for _ in stream:
        pass

    assert _logged_usage(fake_backend) == _usage_logged(1)


def test_openai_responses_create__async__only_search_actions_counted_in_usage(
    fake_backend,
):
    body = _response(
        [
            _web_search_call(1),
            _web_search_call(2, "find_in_page"),
            _web_search_call(3),
            MESSAGE,
        ]
    )
    client = track_openai(
        _client(_json_handler(body), openai.AsyncOpenAI, httpx2.AsyncClient)
    )

    async def run() -> None:
        await client.responses.create(model=MODEL_FOR_TESTS, input="Weather?")

    asyncio.run(run())

    assert _logged_usage(fake_backend) == _usage_logged(2)
