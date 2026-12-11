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
        200, headers={"content-type": "audio/mpeg"}, content=AUDIO_BYTES
    )


def _assert_tts_span_logged(fake_backend):
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]

    assert llm_span.name == "audio.speech.with_streaming_response.create"
    assert llm_span.input == {"input": INPUT_TEXT, "voice": "alloy"}
    assert llm_span.model == MODEL
    assert llm_span.provider == "openai"
    assert llm_span.usage["prompt_tokens"] == len(INPUT_TEXT)


def test_openai_client_audio_speech_with_streaming_response__happyflow(
    fake_backend,
):
    wrapped_client = track_openai(
        openai.OpenAI(
            api_key="fake-api-key",
            http_client=httpx.Client(transport=httpx.MockTransport(_speech_response)),
        )
    )

    with wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    ) as response:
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
    wrapped_client = track_openai(
        openai.AsyncOpenAI(
            api_key="fake-api-key",
            http_client=httpx.AsyncClient(
                transport=httpx.MockTransport(_speech_response)
            ),
        )
    )

    async with wrapped_client.audio.speech.with_streaming_response.create(
        model=MODEL, voice="alloy", input=INPUT_TEXT
    ) as response:
        audio = b"".join([chunk async for chunk in response.iter_bytes()])

    assert audio == AUDIO_BYTES

    opik.flush_tracker()

    _assert_tts_span_logged(fake_backend)
