import json

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

MODEL = "gpt-4o-mini"


def _chunk(content, finish_reason=None):
    return {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": MODEL,
        "choices": [
            {
                "index": 0,
                "delta": {"role": "assistant", "content": content},
                "finish_reason": finish_reason,
            }
        ],
    }


def _handler(request):
    events = [_chunk("one "), _chunk("two", "stop")]
    body = "".join(f"data: {json.dumps(e)}\n\n" for e in events) + "data: [DONE]\n\n"
    return httpx.Response(
        200, content=body.encode(), headers={"content-type": "text/event-stream"}
    )


def _create_kwargs():
    return dict(model=MODEL, messages=[{"role": "user", "content": "hi"}], stream=True)


def _assert_span_ended_with_output(fake_backend):
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.end_time is not None
    assert llm_span.output["choices"][0]["message"]["content"] == "one two"


def test_openai_stream__read_with_next__span_ended_with_output(fake_backend):
    client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
        )
    )
    stream = client.chat.completions.create(**_create_kwargs())

    contents = []
    while True:
        try:
            contents.append(next(stream).choices[0].delta.content)
        except StopIteration:
            break

    assert contents == ["one ", "two"]
    _assert_span_ended_with_output(fake_backend)


@pytest.mark.asyncio
async def test_openai_async_stream__read_with_anext__span_ended_with_output(
    fake_backend,
):
    client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(_handler)),
        )
    )
    stream = await client.chat.completions.create(**_create_kwargs())

    contents = []
    while True:
        try:
            contents.append((await stream.__anext__()).choices[0].delta.content)
        except StopAsyncIteration:
            break

    assert contents == ["one ", "two"]
    _assert_span_ended_with_output(fake_backend)


def test_untracked_openai_stream__read_with_next__still_works(fake_backend):
    track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
        )
    ).chat.completions.create(**_create_kwargs()).close()
    untracked = openai.OpenAI(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_handler)),
    )
    stream = untracked.chat.completions.create(**_create_kwargs())

    assert next(stream).choices[0].delta.content == "one "
    assert [c.choices[0].delta.content for c in stream] == ["two"]
