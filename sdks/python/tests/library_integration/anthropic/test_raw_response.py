import json

import anthropic
import httpx2 as httpx
import pydantic
import pytest

import opik
from opik import config
from opik.integrations.anthropic import track_anthropic

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

MODEL = "claude-sonnet-4-5"
MESSAGES = [{"role": "user", "content": "Tell a fact"}]
REQUEST = {"model": MODEL, "max_tokens": 10, "messages": MESSAGES}

MESSAGE_PAYLOAD = {
    "id": "msg_1",
    "type": "message",
    "role": "assistant",
    "model": MODEL,
    "content": [{"type": "text", "text": "Some response"}],
    "stop_reason": "end_turn",
    "stop_sequence": None,
    "usage": {"input_tokens": 5, "output_tokens": 2},
}

MALFORMED_BODY = '{"id": "msg_1", "content": ['

STREAM_EVENTS = [
    {
        "type": "message_start",
        "message": {
            **MESSAGE_PAYLOAD,
            "content": [],
            "stop_reason": None,
            "usage": {"input_tokens": 5, "output_tokens": 0},
        },
    },
    {
        "type": "content_block_start",
        "index": 0,
        "content_block": {"type": "text", "text": ""},
    },
    {
        "type": "content_block_delta",
        "index": 0,
        "delta": {"type": "text_delta", "text": "Some response"},
    },
    {"type": "content_block_stop", "index": 0},
    {
        "type": "message_delta",
        "delta": {"stop_reason": "end_turn", "stop_sequence": None},
        "usage": {"output_tokens": 2},
    },
    {"type": "message_stop"},
]
STREAM_EVENT_TYPES = [event["type"] for event in STREAM_EVENTS]


class Fact(pydantic.BaseModel):
    """An output format that the text of `MESSAGE_PAYLOAD` doesn't match."""

    year: int


class _Body(httpx.SyncByteStream, httpx.AsyncByteStream):
    """A body that is read from the connection, unlike one passed as bytes."""

    def __init__(self, chunks):
        self._chunks = chunks

    def __iter__(self):
        yield from self._chunks

    async def __aiter__(self):
        for chunk in self._chunks:
            yield chunk


def _respond(request: httpx.Request) -> httpx.Response:
    if json.loads(request.content).get("stream"):
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            stream=_Body(
                f"event: {event['type']}\ndata: {json.dumps(event)}\n\n".encode()
                for event in STREAM_EVENTS
            ),
        )

    return httpx.Response(
        200,
        headers={"content-type": "application/json"},
        stream=_Body([json.dumps(MESSAGE_PAYLOAD).encode()]),
    )


def _respond_with_malformed_body(request: httpx.Request) -> httpx.Response:
    return httpx.Response(
        200,
        headers={"content-type": "application/json"},
        stream=_Body([MALFORMED_BODY.encode()]),
    )


@pytest.fixture
def anthropic_client():
    return anthropic.Anthropic(
        api_key="fake-api-key",
        http_client=httpx.Client(transport=httpx.MockTransport(_respond)),
    )


@pytest.fixture
def async_anthropic_client():
    return anthropic.AsyncAnthropic(
        api_key="fake-api-key",
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(_respond)),
    )


def _messages_resource(client, is_beta):
    return client.beta.messages if is_beta else client.messages


def _assert_call_logged(fake_backend, name, input, output, metadata, usage):
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        input=input,
        output=output,
        tags=["anthropic"],
        metadata=metadata,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=config.OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name=name,
                input=input,
                output=output,
                tags=["anthropic"],
                metadata=metadata,
                usage=usage,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=config.OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                model=MODEL,
                provider="anthropic",
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def _assert_message_logged(fake_backend, name, input):
    _assert_call_logged(
        fake_backend,
        name=name,
        input=input,
        output={
            "content": [ANY_DICT.containing({"type": "text", "text": "Some response"})]
        },
        metadata=ANY_DICT.containing(
            {"created_from": "anthropic", "model": MODEL, "id": "msg_1"}
        ),
        usage=ANY_DICT.containing(
            {
                "prompt_tokens": 5,
                "completion_tokens": 2,
                "total_tokens": 7,
                "original_usage.input_tokens": 5,
                "original_usage.output_tokens": 2,
            }
        ),
    )


def _assert_created_message_logged(fake_backend, is_beta):
    _assert_message_logged(
        fake_backend,
        name="anthropic_beta_messages_create"
        if is_beta
        else "anthropic_messages_create",
        input={"messages": MESSAGES},
    )


def _assert_malformed_body_logged(fake_backend):
    _assert_call_logged(
        fake_backend,
        name="anthropic_messages_create",
        input={"messages": MESSAGES},
        output={"error": MALFORMED_BODY},
        metadata=ANY_DICT.containing({"created_from": "anthropic", "model": MODEL}),
        usage=None,
    )


@pytest.mark.parametrize("is_beta", [False, True])
def test_anthropic_messages_create__called_via_with_raw_response__message_content_and_usage_logged(
    fake_backend, anthropic_client, is_beta
):
    messages = _messages_resource(track_anthropic(anthropic_client), is_beta)

    raw_response = messages.with_raw_response.create(**REQUEST)

    assert raw_response.headers["content-type"] == "application/json"
    assert raw_response.parse().content[0].text == "Some response"

    _assert_created_message_logged(fake_backend, is_beta)


@pytest.mark.asyncio
@pytest.mark.parametrize("is_beta", [False, True])
async def test_async_anthropic_messages_create__called_via_with_raw_response__message_content_and_usage_logged(
    fake_backend, async_anthropic_client, is_beta
):
    messages = _messages_resource(track_anthropic(async_anthropic_client), is_beta)

    raw_response = await messages.with_raw_response.create(**REQUEST)

    assert raw_response.headers["content-type"] == "application/json"
    assert (await raw_response.parse()).content[0].text == "Some response"

    _assert_created_message_logged(fake_backend, is_beta)


@pytest.mark.parametrize("is_beta", [False, True])
def test_anthropic_messages_create__streamed_via_with_raw_response__message_content_and_usage_logged(
    fake_backend, anthropic_client, is_beta
):
    """The caller gets a raw response, and the span ends once the stream inside it
    was read."""
    messages = _messages_resource(track_anthropic(anthropic_client), is_beta)

    raw_response = messages.with_raw_response.create(**REQUEST, stream=True)
    assert raw_response.headers["content-type"] == "text/event-stream"

    with raw_response.parse() as stream:
        assert [event.type for event in stream] == STREAM_EVENT_TYPES

    _assert_created_message_logged(fake_backend, is_beta)


@pytest.mark.asyncio
@pytest.mark.parametrize("is_beta", [False, True])
async def test_async_anthropic_messages_create__streamed_via_with_raw_response__message_content_and_usage_logged(
    fake_backend, async_anthropic_client, is_beta
):
    messages = _messages_resource(track_anthropic(async_anthropic_client), is_beta)

    raw_response = await messages.with_raw_response.create(**REQUEST, stream=True)
    assert raw_response.headers["content-type"] == "text/event-stream"

    async with await raw_response.parse() as stream:
        assert [event.type async for event in stream] == STREAM_EVENT_TYPES

    _assert_created_message_logged(fake_backend, is_beta)


def test_anthropic_beta_messages_parse__raw_response_does_not_match_output_format__message_logged_and_only_callers_parse_raises(
    fake_backend, anthropic_client
):
    wrapped_client = track_anthropic(anthropic_client)

    raw_response = wrapped_client.beta.messages.with_raw_response.parse(
        **REQUEST, output_format=Fact
    )

    with pytest.raises(pydantic.ValidationError):
        raw_response.parse()

    _assert_message_logged(
        fake_backend,
        name="anthropic_beta_messages_parse",
        input={"messages": MESSAGES, "output_format": ANY_BUT_NONE},
    )


@pytest.mark.asyncio
async def test_async_anthropic_beta_messages_parse__raw_response_does_not_match_output_format__message_logged_and_only_callers_parse_raises(
    fake_backend, async_anthropic_client
):
    wrapped_client = track_anthropic(async_anthropic_client)

    raw_response = await wrapped_client.beta.messages.with_raw_response.parse(
        **REQUEST, output_format=Fact
    )

    with pytest.raises(pydantic.ValidationError):
        await raw_response.parse()

    _assert_message_logged(
        fake_backend,
        name="anthropic_beta_messages_parse",
        input={"messages": MESSAGES, "output_format": ANY_BUT_NONE},
    )


def test_anthropic_messages_create__raw_response_body_is_malformed__body_logged_and_caller_gets_error_from_parse(
    fake_backend,
):
    client = anthropic.Anthropic(
        api_key="fake-api-key",
        http_client=httpx.Client(
            transport=httpx.MockTransport(_respond_with_malformed_body)
        ),
    )
    wrapped_client = track_anthropic(client)

    raw_response = wrapped_client.messages.with_raw_response.create(**REQUEST)

    assert raw_response.http_response.text == MALFORMED_BODY
    with pytest.raises(json.JSONDecodeError):
        raw_response.parse()

    _assert_malformed_body_logged(fake_backend)


@pytest.mark.asyncio
async def test_async_anthropic_messages_create__raw_response_body_is_malformed__body_logged_and_caller_gets_error_from_parse(
    fake_backend,
):
    client = anthropic.AsyncAnthropic(
        api_key="fake-api-key",
        http_client=httpx.AsyncClient(
            transport=httpx.MockTransport(_respond_with_malformed_body)
        ),
    )
    wrapped_client = track_anthropic(client)

    raw_response = await wrapped_client.messages.with_raw_response.create(**REQUEST)

    assert raw_response.http_response.text == MALFORMED_BODY
    with pytest.raises(json.JSONDecodeError):
        await raw_response.parse()

    _assert_malformed_body_logged(fake_backend)


@pytest.mark.parametrize("stream", [False, True])
def test_anthropic_messages_create__called_via_with_streaming_response__body_is_left_for_the_caller(
    fake_backend, anthropic_client, stream
):
    """`with_streaming_response` returns the same class as `with_raw_response`, but the
    caller decides when and how the body is read. The span can't wait for that."""
    wrapped_client = track_anthropic(anthropic_client)

    with wrapped_client.messages.with_streaming_response.create(
        **REQUEST, stream=stream
    ) as response:
        assert not response.http_response.is_stream_consumed
        body = b"".join(response.iter_bytes())

    assert b"Some response" in body

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].spans[0].end_time is not None


@pytest.mark.asyncio
@pytest.mark.parametrize("stream", [False, True])
async def test_async_anthropic_messages_create__called_via_with_streaming_response__body_is_left_for_the_caller(
    fake_backend, async_anthropic_client, stream
):
    wrapped_client = track_anthropic(async_anthropic_client)

    async with wrapped_client.messages.with_streaming_response.create(
        **REQUEST, stream=stream
    ) as response:
        assert not response.http_response.is_stream_consumed
        body = b"".join([chunk async for chunk in response.iter_bytes()])

    assert b"Some response" in body

    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].spans[0].end_time is not None
