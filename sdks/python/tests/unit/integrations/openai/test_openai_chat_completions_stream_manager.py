import json

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

MODEL = "gpt-4o-mini"


def _stream_response(request: httpx.Request) -> httpx.Response:
    question = json.loads(request.content)["messages"][0]["content"]
    chunk = {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": MODEL,
        "choices": [
            {
                "index": 0,
                "finish_reason": "stop",
                "delta": {"role": "assistant", "content": f"answer to {question}"},
            }
        ],
    }
    body = f"data: {json.dumps(chunk)}\n\ndata: [DONE]\n\n"
    return httpx.Response(
        200, headers={"content-type": "text/event-stream"}, content=body.encode()
    )


async def _async_stream_response(request: httpx.Request) -> httpx.Response:
    return _stream_response(request)


def _messages(question):
    return [{"role": "user", "content": question}]


def _assert_each_span_ended_with_its_own_answer(fake_backend, questions):
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == len(questions)
    for trace_tree, question in zip(fake_backend.trace_trees, questions):
        llm_span = trace_tree.spans[0]
        assert llm_span.input["messages"] == _messages(question)
        assert llm_span.end_time is not None
        assert (
            llm_span.output["choices"][0]["message"]["content"]
            == f"answer to {question}"
        )


def test_openai_client_beta_chat_completions_stream__then_chat_completions_stream__each_span_ends_with_its_own_answer(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_stream_response)),
        )
    )

    with wrapped_client.beta.chat.completions.stream(
        model=MODEL, messages=_messages("Q1")
    ) as stream:
        for _ in stream:
            pass

    with wrapped_client.chat.completions.stream(
        model=MODEL, messages=_messages("Q2")
    ) as stream:
        for _ in stream:
            pass

    _assert_each_span_ended_with_its_own_answer(fake_backend, ["Q1", "Q2"])


def test_openai_client_beta_chat_completions_stream__two_managers_created_before_entered__each_span_ends_with_its_own_answer(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_stream_response)),
        )
    )

    first_stream_manager = wrapped_client.beta.chat.completions.stream(
        model=MODEL, messages=_messages("Q1")
    )
    second_stream_manager = wrapped_client.beta.chat.completions.stream(
        model=MODEL, messages=_messages("Q2")
    )

    with first_stream_manager as stream:
        for _ in stream:
            pass

    with second_stream_manager as stream:
        for _ in stream:
            pass

    _assert_each_span_ended_with_its_own_answer(fake_backend, ["Q1", "Q2"])


@pytest.mark.asyncio
async def test_async_openai_client_beta_chat_completions_stream__then_chat_completions_stream__each_span_ends_with_its_own_answer(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(
                transport=httpx.MockTransport(_async_stream_response)
            ),
        )
    )

    async with wrapped_client.beta.chat.completions.stream(
        model=MODEL, messages=_messages("Q1")
    ) as stream:
        async for _ in stream:
            pass

    async with wrapped_client.chat.completions.stream(
        model=MODEL, messages=_messages("Q2")
    ) as stream:
        async for _ in stream:
            pass

    _assert_each_span_ended_with_its_own_answer(fake_backend, ["Q1", "Q2"])
