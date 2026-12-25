import json

import aisuite
import httpx
import openai
import pytest
from aisuite.framework import ChatCompletionResponse
from aisuite.framework.chat_completion_chunk import (
    ChatCompletionChunk,
    ChoiceDelta,
    ChoiceDeltaFunction,
    ChoiceDeltaToolCall,
    StreamChoice,
)
from aisuite.framework.message import (
    ChatCompletionMessageToolCall,
    CompletionUsage,
    Function,
    Message,
)

import opik
from opik.integrations.aisuite import track_aisuite

from ... import llm_constants
from ...testlib import ANY_BUT_NONE, SpanModel, TraceModel, assert_equal


class _FakeProvider:
    """Returns what aisuite's non-OpenAI providers build for a tool-use reply."""

    def __init__(self, usage):
        self._usage = usage

    def chat_completions_create(self, model, messages, **kwargs):
        response = ChatCompletionResponse()
        response.choices[0].finish_reason = "tool_calls"
        response.choices[0].message = Message(
            role="assistant",
            content=None,
            tool_calls=[
                ChatCompletionMessageToolCall(
                    id="toolu_1",
                    type="function",
                    function=Function(
                        name="get_weather", arguments='{"city": "Paris"}'
                    ),
                )
            ],
        )
        response.usage = self._usage
        return response


@pytest.mark.parametrize(
    "usage",
    [
        CompletionUsage(prompt_tokens=12, completion_tokens=5, total_tokens=17),
        # aisuite's Cohere provider sets usage as a plain dict
        {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17},
    ],
    ids=["completion_usage", "dict"],
)
def test_aisuite_non_openai_provider__tool_calls_and_usage_logged(fake_backend, usage):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeProvider(usage)
    wrapped_client = track_aisuite(client)

    messages = [{"role": "user", "content": "What's the weather in Paris?"}]
    wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=messages,
    )

    opik.flush_tracker()

    expected_output = {
        "choices": [
            {
                "message": {
                    "content": None,
                    "reasoning_content": None,
                    "tool_calls": [
                        {
                            "id": "toolu_1",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city": "Paris"}',
                            },
                        }
                    ],
                    "role": "assistant",
                    "refusal": None,
                },
                "finish_reason": "tool_calls",
            }
        ]
    }
    expected_usage = {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17}
    expected_metadata = {
        "model": llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        "created_from": "aisuite",
        "type": "aisuite_chat",
    }

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input={"messages": messages},
        output=expected_output,
        tags=["aisuite"],
        metadata=expected_metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_create",
                input={"messages": messages},
                output=expected_output,
                tags=["aisuite"],
                metadata={**expected_metadata, "usage": expected_usage},
                usage={
                    **expected_usage,
                    "original_usage.prompt_tokens": 12,
                    "original_usage.completion_tokens": 5,
                    "original_usage.total_tokens": 17,
                },
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                model=llm_constants.ANTHROPIC_CLAUDE_HAIKU,
                provider="anthropic",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


class _FakeStreamingProvider:
    """Yields the chunks aisuite's non-OpenAI providers build for `stream=True`."""

    def chat_completions_create_stream(self, model, messages, **kwargs):
        yield ChatCompletionChunk(
            choices=[StreamChoice(delta=ChoiceDelta(role="assistant", content=""))]
        )
        yield ChatCompletionChunk(
            choices=[StreamChoice(delta=ChoiceDelta(content="Hel"))]
        )
        yield ChatCompletionChunk(
            choices=[StreamChoice(delta=ChoiceDelta(content="lo"))]
        )
        yield ChatCompletionChunk(
            choices=[StreamChoice(finish_reason="stop")],
            usage=CompletionUsage(
                prompt_tokens=12, completion_tokens=5, total_tokens=17
            ),
        )


def test_aisuite_non_openai_provider__stream__aggregated_output_and_usage_logged(
    fake_backend,
):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeStreamingProvider()
    wrapped_client = track_aisuite(client)

    messages = [{"role": "user", "content": "Say hello"}]
    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=messages,
        stream=True,
    )
    text = "".join(chunk.choices[0].delta.content or "" for chunk in stream)

    opik.flush_tracker()

    expected_output = {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello"},
                "finish_reason": "stop",
            }
        ]
    }
    expected_usage = {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17}
    expected_metadata = {
        "stream": True,
        "model": llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        "created_from": "aisuite",
        "type": "aisuite_chat",
    }

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_create",
        input={"messages": messages},
        output=expected_output,
        tags=["aisuite"],
        metadata=expected_metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="chat_completion_create",
                input={"messages": messages},
                output=expected_output,
                tags=["aisuite"],
                metadata={**expected_metadata, "usage": expected_usage},
                usage={
                    **expected_usage,
                    "original_usage.prompt_tokens": 12,
                    "original_usage.completion_tokens": 5,
                    "original_usage.total_tokens": 17,
                },
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
                model=llm_constants.ANTHROPIC_CLAUDE_HAIKU,
                provider="anthropic",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert text == "Hello"
    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


class _FakeToolCallStreamingProvider:
    def chat_completions_create_stream(self, model, messages, **kwargs):
        yield ChatCompletionChunk(
            choices=[
                StreamChoice(
                    delta=ChoiceDelta(
                        role="assistant",
                        tool_calls=[
                            ChoiceDeltaToolCall(
                                index=0,
                                id="call_1",
                                type="function",
                                function=ChoiceDeltaFunction(
                                    name="get_weather", arguments='{"city": '
                                ),
                            )
                        ],
                    )
                )
            ]
        )
        yield ChatCompletionChunk(
            choices=[
                StreamChoice(
                    delta=ChoiceDelta(
                        tool_calls=[
                            ChoiceDeltaToolCall(
                                index=0,
                                function=ChoiceDeltaFunction(arguments='"Paris"}'),
                            )
                        ]
                    )
                )
            ]
        )
        yield ChatCompletionChunk(choices=[StreamChoice(finish_reason="tool_calls")])


def test_aisuite_non_openai_provider__stream_with_tool_call__tool_call_logged(
    fake_backend,
):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeToolCallStreamingProvider()
    wrapped_client = track_aisuite(client)

    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=[{"role": "user", "content": "Weather in Paris?"}],
        stream=True,
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    assert span.output["choices"][0]["finish_reason"] == "tool_calls"
    assert span.output["choices"][0]["message"]["tool_calls"] == [
        {
            "id": "call_1",
            "type": "function",
            "function": {"name": "get_weather", "arguments": '{"city": "Paris"}'},
        }
    ]


class _FakeUsageOnlyLastChunkStreamingProvider:
    """Ends the way `stream_options={"include_usage": True}` does: a chunk with no choices."""

    def chat_completions_create_stream(self, model, messages, **kwargs):
        yield ChatCompletionChunk(
            choices=[StreamChoice(delta=ChoiceDelta(role="assistant", content="Hi"))]
        )
        yield ChatCompletionChunk(choices=[StreamChoice(finish_reason="stop")])
        yield ChatCompletionChunk(
            choices=[],
            usage=CompletionUsage(prompt_tokens=3, completion_tokens=1, total_tokens=4),
        )


def test_aisuite_non_openai_provider__stream_ends_with_usage_only_chunk__output_and_usage_logged(
    fake_backend,
):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeUsageOnlyLastChunkStreamingProvider()
    wrapped_client = track_aisuite(client)

    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=[{"role": "user", "content": "Hi"}],
        stream=True,
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    assert span.output == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hi"},
                "finish_reason": "stop",
            }
        ]
    }
    assert span.usage["total_tokens"] == 4


def test_aisuite_non_openai_provider__stream_abandoned_early__span_ends_with_text_read_so_far(
    fake_backend,
):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeStreamingProvider()
    wrapped_client = track_aisuite(client)

    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=[{"role": "user", "content": "Hi"}],
        stream=True,
    )
    for chunk in stream:
        if chunk.choices[0].delta.content == "Hel":
            break
    stream.close()

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    span = fake_backend.trace_trees[0].spans[0]
    assert span.end_time is not None
    assert span.error_info is None
    assert span.output["choices"][0]["message"]["content"] == "Hel"


class _FakeTwoChoiceStreamingProvider:
    def chat_completions_create_stream(self, model, messages, **kwargs):
        yield ChatCompletionChunk(
            choices=[
                StreamChoice(
                    index=0, delta=ChoiceDelta(role="assistant", content="Hi")
                ),
                StreamChoice(
                    index=1, delta=ChoiceDelta(role="assistant", content="Hey")
                ),
            ]
        )
        yield ChatCompletionChunk(
            choices=[
                StreamChoice(index=1, delta=ChoiceDelta(content=" there")),
                StreamChoice(index=0, delta=ChoiceDelta(content="!")),
            ]
        )
        yield ChatCompletionChunk(
            choices=[
                StreamChoice(index=0, finish_reason="stop"),
                StreamChoice(index=1, finish_reason="length"),
            ]
        )


def test_aisuite_non_openai_provider__stream_with_two_choices__both_choices_logged(
    fake_backend,
):
    client = aisuite.Client()
    client.providers["anthropic"] = _FakeTwoChoiceStreamingProvider()
    wrapped_client = track_aisuite(client)

    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_ANTHROPIC_CLAUDE_HAIKU,
        messages=[{"role": "user", "content": "Greet me"}],
        stream=True,
        n=2,
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    assert span.output == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hi!"},
                "finish_reason": "stop",
            },
            {
                "index": 1,
                "message": {"role": "assistant", "content": "Hey there"},
                "finish_reason": "length",
            },
        ]
    }


def _openai_sse_stream(chunks):
    body = "".join(f"data: {json.dumps(chunk)}\n\n" for chunk in chunks)
    response = httpx.Response(
        200,
        content=(body + "data: [DONE]\n\n").encode(),
        headers={"content-type": "text/event-stream"},
        request=httpx.Request("POST", "http://127.0.0.1:9/v1/chat/completions"),
    )
    return openai.Stream(
        cast_to=openai.types.chat.ChatCompletionChunk,
        response=response,
        client=openai.OpenAI(api_key="not-used", base_url="http://127.0.0.1:9/v1"),
    )


def test_aisuite_openai_stream_object__stream__type_kept_and_logged(fake_backend):
    # aisuite 0.1.x passes stream=True to the openai SDK and returns its Stream.
    base = {"id": "c1", "object": "chat.completion.chunk", "created": 1, "model": "m"}
    chunks = [
        {
            **base,
            "choices": [{"index": 0, "delta": {"role": "assistant", "content": "Hel"}}],
        },
        {
            **base,
            "choices": [
                {"index": 0, "delta": {"content": "lo"}, "finish_reason": "stop"}
            ],
        },
        {
            **base,
            "choices": [],
            "usage": {"prompt_tokens": 12, "completion_tokens": 5, "total_tokens": 17},
        },
    ]
    client = aisuite.Client()
    client.chat.completions.create = lambda model, messages, **kwargs: (
        _openai_sse_stream(chunks)
    )
    wrapped_client = track_aisuite(client)

    stream = wrapped_client.chat.completions.create(
        model=llm_constants.AISUITE_OPENAI_GPT_LUNA,
        messages=[{"role": "user", "content": "Say hello"}],
        stream=True,
    )
    with stream:
        text = "".join(c.choices[0].delta.content or "" for c in stream if c.choices)

    opik.flush_tracker()

    assert type(stream) is openai.Stream
    assert text == "Hello"
    span = fake_backend.trace_trees[0].spans[0]
    assert span.output == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello"},
                "finish_reason": "stop",
            }
        ]
    }
    assert span.usage["total_tokens"] == 17
