import json

import httpx
import openai
import pydantic
import pytest

import opik
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.openai import track_openai

from ....testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

MODEL = "gpt-4o-mini"
MESSAGES = [{"role": "user", "content": "Tell a fact"}]

COMPLETION_PAYLOAD = {
    "id": "chatcmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": MODEL,
    "choices": [
        {
            "index": 0,
            "finish_reason": "stop",
            "message": {"role": "assistant", "content": "Some response"},
        }
    ],
    "usage": {"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7},
}

COMPLETION_CHUNK = {
    **COMPLETION_PAYLOAD,
    "object": "chat.completion.chunk",
    "choices": [
        {
            "index": 0,
            "finish_reason": "stop",
            "delta": {"role": "assistant", "content": "Some response"},
        }
    ],
}

RESPONSE_PAYLOAD = {
    "id": "resp-1",
    "object": "response",
    "created_at": 1,
    "model": MODEL,
    "status": "completed",
    "output": [
        {
            "type": "message",
            "id": "msg-1",
            "status": "completed",
            "role": "assistant",
            "content": [
                {"type": "output_text", "text": "Some response", "annotations": []}
            ],
        }
    ],
    "parallel_tool_calls": True,
    "tool_choice": "auto",
    "tools": [],
    "usage": {
        "input_tokens": 5,
        "output_tokens": 2,
        "total_tokens": 7,
        "input_tokens_details": {"cached_tokens": 0},
        "output_tokens_details": {"reasoning_tokens": 0},
    },
}

PAYLOADS_BY_PATH = {
    "/v1/chat/completions": COMPLETION_PAYLOAD,
    "/v1/responses": RESPONSE_PAYLOAD,
}

STREAM_EVENTS_BY_PATH = {
    "/v1/chat/completions": COMPLETION_CHUNK,
    "/v1/responses": {
        "type": "response.completed",
        "sequence_number": 0,
        "response": RESPONSE_PAYLOAD,
    },
}


def _respond(request: httpx.Request) -> httpx.Response:
    path = request.url.path
    if json.loads(request.content).get("stream"):
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            content=f"data: {json.dumps(STREAM_EVENTS_BY_PATH[path])}\n\n".encode(),
        )

    return httpx.Response(200, json=PAYLOADS_BY_PATH[path])


@pytest.fixture
def openai_client():
    return openai.OpenAI(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_respond)),
    )


@pytest.fixture
def async_openai_client():
    return openai.AsyncOpenAI(
        api_key="fake-api-key",
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(_respond)),
    )


def _assert_call_logged(fake_backend, name, input, output, metadata, original_usage):
    opik.flush_tracker()

    expected_metadata = ANY_DICT.containing(
        {"created_from": "openai", "model": MODEL, **metadata}
    )
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input=input,
        output=output,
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
                name=name,
                input=input,
                output=output,
                tags=["openai"],
                metadata=expected_metadata,
                usage=ANY_DICT.containing(
                    {
                        "prompt_tokens": 5,
                        "completion_tokens": 2,
                        "total_tokens": 7,
                        **{f"original_usage.{k}": v for k, v in original_usage.items()},
                    }
                ),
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


def _assert_chat_completion_logged(fake_backend, name):
    _assert_call_logged(
        fake_backend,
        name=name,
        input={"messages": MESSAGES},
        output={
            "choices": [
                ANY_DICT.containing(
                    {
                        "index": 0,
                        "finish_reason": "stop",
                        "message": ANY_DICT.containing(
                            {"role": "assistant", "content": "Some response"}
                        ),
                    }
                )
            ]
        },
        metadata={"type": "openai_chat", "id": "chatcmpl-1"},
        original_usage={"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7},
    )


def _assert_responses_call_logged(fake_backend, name):
    _assert_call_logged(
        fake_backend,
        name=name,
        input={"input": "Tell a fact"},
        output={
            "output": [
                ANY_DICT.containing(
                    {
                        "type": "message",
                        "id": "msg-1",
                        "status": "completed",
                        "role": "assistant",
                        "content": [
                            ANY_DICT.containing(
                                {
                                    "type": "output_text",
                                    "text": "Some response",
                                    "annotations": [],
                                }
                            )
                        ],
                    }
                )
            ],
            "reasoning": None,
        },
        metadata={"type": "openai_responses", "id": "resp-1"},
        original_usage={"input_tokens": 5, "output_tokens": 2, "total_tokens": 7},
    )


def test_openai_client_chat_completions_create__called_via_with_raw_response__completion_content_and_usage_logged(
    fake_backend, openai_client
):
    """CrewAI and LiteLLM call `with_raw_response.create()` to read response headers,
    which returns the unparsed HTTP response instead of a ChatCompletion."""
    wrapped_client = track_openai(openai_client)

    raw_response = wrapped_client.chat.completions.with_raw_response.create(
        model=MODEL, messages=MESSAGES
    )

    assert raw_response.parse().choices[0].message.content == "Some response"

    _assert_chat_completion_logged(fake_backend, name="chat_completion_create")


def test_openai_client_chat_completions_create__streamed_via_with_raw_response__completion_content_and_usage_logged(
    fake_backend, openai_client
):
    """LiteLLM streams this way, and so does langchain-openai when it reads response
    headers. The caller gets a raw response, and the span ends once the stream inside
    it was read."""
    wrapped_client = track_openai(openai_client)

    raw_response = wrapped_client.chat.completions.with_raw_response.create(
        model=MODEL, messages=MESSAGES, stream=True
    )
    assert raw_response.headers["content-type"] == "text/event-stream"

    with raw_response.parse() as stream:
        assert [c.choices[0].delta.content for c in stream] == ["Some response"]

    _assert_chat_completion_logged(fake_backend, name="chat_completion_stream")


@pytest.mark.asyncio
async def test_async_openai_client_chat_completions_create__streamed_via_with_raw_response__completion_content_and_usage_logged(
    fake_backend, async_openai_client
):
    wrapped_client = track_openai(async_openai_client)

    raw_response = await wrapped_client.chat.completions.with_raw_response.create(
        model=MODEL, messages=MESSAGES, stream=True
    )
    assert raw_response.headers["content-type"] == "text/event-stream"

    async with raw_response.parse() as stream:
        assert [c.choices[0].delta.content async for c in stream] == ["Some response"]

    _assert_chat_completion_logged(fake_backend, name="chat_completion_stream")


def test_openai_client_chat_completions_parse__raw_response_does_not_match_response_format__only_callers_parse_raises(
    fake_backend, openai_client
):
    class Fact(pydantic.BaseModel):
        year: int

    wrapped_client = track_openai(openai_client)

    raw_response = wrapped_client.chat.completions.with_raw_response.parse(
        model=MODEL, messages=MESSAGES, response_format=Fact
    )

    with pytest.raises(pydantic.ValidationError):
        raw_response.parse()


@pytest.mark.parametrize("method_name", ["create", "parse"])
def test_openai_client_responses__called_via_with_raw_response__response_content_and_usage_logged(
    fake_backend, openai_client, method_name
):
    """langchain-openai calls the Responses API through `with_raw_response` to
    read response headers, which returns the unparsed HTTP response instead of
    a Response."""
    wrapped_client = track_openai(openai_client)

    method = getattr(wrapped_client.responses.with_raw_response, method_name)
    raw_response = method(model=MODEL, input="Tell a fact")

    assert raw_response.parse().output_text == "Some response"

    _assert_responses_call_logged(fake_backend, name=f"responses_{method_name}")


@pytest.mark.asyncio
@pytest.mark.parametrize("method_name", ["create", "parse"])
async def test_async_openai_client_responses__called_via_with_raw_response__response_content_and_usage_logged(
    fake_backend, async_openai_client, method_name
):
    wrapped_client = track_openai(async_openai_client)

    method = getattr(wrapped_client.responses.with_raw_response, method_name)
    raw_response = await method(model=MODEL, input="Tell a fact")

    assert raw_response.parse().output_text == "Some response"

    _assert_responses_call_logged(fake_backend, name=f"responses_{method_name}")


def test_openai_client_responses_create__streamed_via_with_raw_response__response_content_and_usage_logged(
    fake_backend, openai_client
):
    """langchain-openai streams this way when it reads response headers. The caller
    gets a raw response, and the span ends once the stream inside it was read."""
    wrapped_client = track_openai(openai_client)

    raw_response = wrapped_client.with_raw_response.responses.create(
        model=MODEL, input="Tell a fact", stream=True
    )
    assert raw_response.headers["content-type"] == "text/event-stream"

    with raw_response.parse() as stream:
        assert [event.type for event in stream] == ["response.completed"]

    _assert_responses_call_logged(fake_backend, name="responses_create")


@pytest.mark.asyncio
async def test_async_openai_client_responses_create__streamed_via_with_raw_response__response_content_and_usage_logged(
    fake_backend, async_openai_client
):
    wrapped_client = track_openai(async_openai_client)

    raw_response = await wrapped_client.with_raw_response.responses.create(
        model=MODEL, input="Tell a fact", stream=True
    )
    assert raw_response.headers["content-type"] == "text/event-stream"

    async with raw_response.parse() as stream:
        assert [event.type async for event in stream] == ["response.completed"]

    _assert_responses_call_logged(fake_backend, name="responses_create")


def test_openai_client_responses_parse__raw_response_does_not_match_text_format__only_callers_parse_raises(
    fake_backend, openai_client
):
    class Fact(pydantic.BaseModel):
        year: int

    wrapped_client = track_openai(openai_client)

    raw_response = wrapped_client.responses.with_raw_response.parse(
        model=MODEL, input="Tell a fact", text_format=Fact
    )

    with pytest.raises(pydantic.ValidationError):
        raw_response.parse()
