import asyncio
import json
from typing import Any, Dict, List

import httpx2
import openai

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


def _web_search_call(index: int, action_type: str = "search") -> Dict[str, Any]:
    action = (
        {"type": "search", "query": "weather in Paris"}
        if action_type == "search"
        else {"type": "open_page", "url": "https://example.com"}
    )
    return {
        "id": f"ws_{index}",
        "type": "web_search_call",
        "status": "completed",
        "action": action,
    }


def _response(output: List[Dict[str, Any]]) -> Dict[str, Any]:
    return {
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


def _json_client(body: Dict[str, Any]) -> openai.OpenAI:
    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, json=body)

    return openai.OpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx2.Client(transport=httpx2.MockTransport(handler)),
    )


def _stream_body(response: Dict[str, Any]) -> bytes:
    events = [
        {
            "type": "response.created",
            "sequence_number": 0,
            "response": {**response, "status": "in_progress", "output": []},
        },
        {"type": "response.completed", "sequence_number": 1, "response": response},
    ]
    return "".join(
        f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events
    ).encode()


def _stream_client(response: Dict[str, Any]) -> openai.OpenAI:
    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(
            200,
            content=_stream_body(response),
            headers={"content-type": "text/event-stream"},
        )

    return openai.OpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx2.Client(transport=httpx2.MockTransport(handler)),
    )


def _logged_usage(fake_backend) -> Dict[str, int]:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    return fake_backend.trace_trees[0].spans[0].usage


def test_openai_responses_create__web_search_calls_in_output__counted_in_usage(
    fake_backend,
):
    body = _response([_web_search_call(1), _web_search_call(2, "open_page"), MESSAGE])
    client = track_openai(_json_client(body))

    client.responses.create(model=MODEL_FOR_TESTS, input="Weather in Paris?")

    assert _logged_usage(fake_backend) == {
        **USAGE_LOGGED,
        "original_usage.web_search_requests": 2,
    }


def test_openai_responses_create__no_web_search_calls__usage_has_no_count(
    fake_backend,
):
    client = track_openai(_json_client(_response([MESSAGE])))

    client.responses.create(model=MODEL_FOR_TESTS, input="Say hi")

    assert _logged_usage(fake_backend) == USAGE_LOGGED


def test_openai_responses_create__other_tool_calls__only_web_search_calls_counted(
    fake_backend,
):
    function_call = {
        "id": "fc_1",
        "type": "function_call",
        "call_id": "call_1",
        "name": "get_weather",
        "arguments": "{}",
        "status": "completed",
    }
    body = _response([function_call, _web_search_call(1), MESSAGE])
    client = track_openai(_json_client(body))

    client.responses.create(model=MODEL_FOR_TESTS, input="Weather in Paris?")

    assert _logged_usage(fake_backend)["original_usage.web_search_requests"] == 1


def test_openai_responses_create__stream_with_web_search_calls__counted_from_completed_response(
    fake_backend,
):
    response = _response([_web_search_call(1), MESSAGE])
    client = track_openai(_stream_client(response))

    stream = client.responses.create(
        model=MODEL_FOR_TESTS, input="Weather in Paris?", stream=True
    )
    for _ in stream:
        pass

    assert _logged_usage(fake_backend) == {
        **USAGE_LOGGED,
        "original_usage.web_search_requests": 1,
    }


def test_openai_responses_create__async__web_search_calls_counted_in_usage(
    fake_backend,
):
    body = _response([_web_search_call(1), _web_search_call(2), MESSAGE])

    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, json=body)

    client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            max_retries=0,
            http_client=httpx2.AsyncClient(transport=httpx2.MockTransport(handler)),
        )
    )

    async def run() -> None:
        await client.responses.create(model=MODEL_FOR_TESTS, input="Weather?")

    asyncio.run(run())

    assert _logged_usage(fake_backend)["original_usage.web_search_requests"] == 2
