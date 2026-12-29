import gc

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

MODEL = "tts-1"
INPUT_TEXT = "Hello world"
AUDIO_BYTES = b"fake-audio-bytes"


def _speech_response(request: httpx.Request) -> httpx.Response:
    return httpx.Response(
        200,
        headers={
            "content-type": "audio/mpeg",
            "content-length": str(len(AUDIO_BYTES)),
        },
        content=AUDIO_BYTES,
    )


def _auth_error_response(request: httpx.Request) -> httpx.Response:
    return httpx.Response(401, json={"error": {"message": "invalid api key"}})


def _sync_client(handler):
    return track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            max_retries=0,
            http_client=httpx.Client(transport=httpx.MockTransport(handler)),
        )
    )


def _async_client(handler):
    return track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            max_retries=0,
            http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
        )
    )


def _assert_single_open_trace_and_span(fake_backend):
    trace_ids = list(fake_backend._trace_observations.keys())
    assert len(trace_ids) == 1
    trace = fake_backend.get_trace(trace_ids[0])
    spans = fake_backend.spans_for_trace(trace_ids[0])
    assert trace is not None and trace.end_time is None
    assert len(spans) == 1 and spans[0].end_time is None


def _assert_tts_span_logged(fake_backend):
    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.name == "audio.speech.with_streaming_response.create"
    assert llm_span.input == {"input": INPUT_TEXT, "voice": "alloy"}
    assert llm_span.model == MODEL
    assert llm_span.provider == "openai"
    assert llm_span.usage["prompt_tokens"] == len(INPUT_TEXT)
    assert llm_span.output == {
        "content_type": "audio/mpeg",
        "content_length": len(AUDIO_BYTES),
    }
    assert llm_span.metadata["audio_bytes"] == len(AUDIO_BYTES)
    assert llm_span.error_info is None
    assert llm_span.end_time is not None
    assert trace_tree.end_time is not None


def test_openai_client_audio_speech_with_streaming_response__happyflow(
    fake_backend,
):
    wrapped_client = _sync_client(_speech_response)

    manager = wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    )

    opik.flush_tracker()
    _assert_single_open_trace_and_span(fake_backend)

    with manager as response:
        opik.flush_tracker()
        _assert_single_open_trace_and_span(fake_backend)
        audio = b"".join(response.iter_bytes())

    assert audio == AUDIO_BYTES

    opik.flush_tracker()
    _assert_tts_span_logged(fake_backend)


@pytest.mark.asyncio
async def test_async_openai_client_audio_speech_with_streaming_response__happyflow(
    fake_backend,
):
    """`with_streaming_response.create` returns an async context manager without
    awaiting anything, even though it wraps the async `speech.create`."""
    wrapped_client = _async_client(_speech_response)

    manager = wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    )

    opik.flush_tracker()
    _assert_single_open_trace_and_span(fake_backend)

    async with manager as response:
        opik.flush_tracker()
        _assert_single_open_trace_and_span(fake_backend)
        audio = b"".join([chunk async for chunk in response.iter_bytes()])

    assert audio == AUDIO_BYTES

    opik.flush_tracker()
    _assert_tts_span_logged(fake_backend)


def test_openai_client_audio_speech_with_streaming_response__http_error_on_enter(
    fake_backend,
):
    wrapped_client = _sync_client(_auth_error_response)

    with pytest.raises(openai.AuthenticationError):
        with wrapped_client.audio.speech.with_streaming_response.create(
            model=MODEL, voice="alloy", input=INPUT_TEXT
        ) as response:
            response.read()

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.error_info is not None
    assert llm_span.error_info["exception_type"] == "AuthenticationError"
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "AuthenticationError"
    assert llm_span.end_time is not None


@pytest.mark.asyncio
async def test_async_openai_client_audio_speech_with_streaming_response__http_error(
    fake_backend,
):
    wrapped_client = _async_client(_auth_error_response)

    with pytest.raises(openai.AuthenticationError):
        async with wrapped_client.audio.speech.with_streaming_response.create(
            model=MODEL, voice="alloy", input=INPUT_TEXT
        ) as response:
            await response.read()

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.error_info is not None
    assert llm_span.error_info["exception_type"] == "AuthenticationError"
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "AuthenticationError"
    assert llm_span.end_time is not None


def test_openai_client_audio_speech_with_streaming_response__error_in_with_block(
    fake_backend,
):
    wrapped_client = _sync_client(_speech_response)

    with pytest.raises(RuntimeError, match="consumer failed"):
        with wrapped_client.audio.speech.with_streaming_response.create(
            model=MODEL, voice="alloy", input=INPUT_TEXT
        ) as response:
            response.read()
            raise RuntimeError("consumer failed")

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.error_info is not None
    assert llm_span.error_info["exception_type"] == "RuntimeError"
    assert "consumer failed" in llm_span.error_info["message"]
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RuntimeError"
    assert llm_span.end_time is not None


@pytest.mark.asyncio
async def test_async_openai_client_audio_speech_with_streaming_response__error_in_block(
    fake_backend,
):
    wrapped_client = _async_client(_speech_response)

    with pytest.raises(RuntimeError, match="async consumer failed"):
        async with wrapped_client.audio.speech.with_streaming_response.create(
            model=MODEL, voice="alloy", input=INPUT_TEXT
        ) as response:
            await response.read()
            raise RuntimeError("async consumer failed")

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.error_info is not None
    assert llm_span.error_info["exception_type"] == "RuntimeError"
    assert "async consumer failed" in llm_span.error_info["message"]
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RuntimeError"
    assert llm_span.end_time is not None


def test_openai_client_audio_speech_with_streaming_response__abandoned_manager_ends(
    fake_backend,
):
    wrapped_client = _sync_client(_speech_response)

    manager = wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    )
    del manager
    gc.collect()

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.end_time is not None
    assert trace_tree.end_time is not None
    assert llm_span.error_info is None


@pytest.mark.asyncio
@pytest.mark.filterwarnings(
    "ignore:coroutine 'AsyncSpeech.create' was never awaited:RuntimeWarning"
)
async def test_async_openai_client_audio_speech_with_streaming_response__abandoned_ends(
    fake_backend,
):
    wrapped_client = _async_client(_speech_response)

    manager = wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    )
    del manager
    gc.collect()

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    llm_span = trace_tree.spans[0]

    assert llm_span.end_time is not None
    assert trace_tree.end_time is not None
    assert llm_span.error_info is None


def test_openai_client_audio_speech_with_streaming_response__forwards_attributes(
    fake_backend,
):
    wrapped_client = _sync_client(_speech_response)

    manager = wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    )
    assert callable(manager._request_func)

    with manager as response:
        response.read()

    opik.flush_tracker()
    _assert_tts_span_logged(fake_backend)
