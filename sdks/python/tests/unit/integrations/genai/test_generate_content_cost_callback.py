"""Unit tests for the ``cost_callback`` of ``track_genai``.

``track_genai(cost_callback=...)`` documents a callable that receives the
``GenerateContentResponse``. These tests run fully offline: the client methods
are replaced with stand-ins that return locally built responses, and the
spans are captured by the ``fake_backend`` fixture.
"""

import asyncio

import pytest
from google import genai
from google.genai import types as genai_types

import opik
from opik.integrations.genai import track_genai

MODEL = "gemini-2.5-flash"


def _response() -> genai_types.GenerateContentResponse:
    return genai_types.GenerateContentResponse(
        candidates=[
            genai_types.Candidate(
                content=genai_types.Content(
                    role="model", parts=[genai_types.Part(text="Minsk")]
                )
            )
        ],
        usage_metadata=genai_types.GenerateContentResponseUsageMetadata(
            prompt_token_count=8,
            candidates_token_count=1,
            thoughts_token_count=40,
            total_token_count=49,
        ),
        model_version=MODEL,
    )


class _RecordingCostCallback:
    """Prices the call from ``usage_metadata``, which only the response object has."""

    def __init__(self) -> None:
        self.received = []

    def __call__(self, response):
        self.received.append(response)
        usage = response.usage_metadata
        return (
            usage.prompt_token_count * 0.30
            + (usage.candidates_token_count + usage.thoughts_token_count) * 2.50
        ) / 1e6


EXPECTED_COST = (8 * 0.30 + (1 + 40) * 2.50) / 1e6


def _assert_callback_got_response_and_cost_logged(fake_backend, callback) -> None:
    assert len(callback.received) == 1
    assert isinstance(callback.received[0], genai_types.GenerateContentResponse)
    assert callback.received[0].usage_metadata.thoughts_token_count == 40

    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.total_cost == pytest.approx(EXPECTED_COST)
    # Usage is still logged, and the logged output is still the candidates dict.
    assert llm_span.usage is not None
    assert list(llm_span.output) == ["candidates"]


def test_track_genai__generate_content__cost_callback_receives_response(fake_backend):
    callback = _RecordingCostCallback()
    client = genai.Client(api_key="test-key")
    response = _response()
    client.models.generate_content = lambda **kwargs: response
    client = track_genai(client, cost_callback=callback)

    client.models.generate_content(model=MODEL, contents="Capital of Belarus?")
    opik.flush_tracker()

    _assert_callback_got_response_and_cost_logged(fake_backend, callback)


def test_track_genai__generate_content_stream__cost_callback_receives_response(
    fake_backend,
):
    callback = _RecordingCostCallback()
    client = genai.Client(api_key="test-key")
    response = _response()
    client.models.generate_content_stream = lambda **kwargs: iter([response])
    client = track_genai(client, cost_callback=callback)

    list(client.models.generate_content_stream(model=MODEL, contents="Capital?"))
    opik.flush_tracker()

    _assert_callback_got_response_and_cost_logged(fake_backend, callback)


def test_track_genai__async_generate_content__cost_callback_receives_response(
    fake_backend,
):
    callback = _RecordingCostCallback()
    client = genai.Client(api_key="test-key")
    response = _response()

    async def stand_in(**kwargs):
        return response

    client.aio.models.generate_content = stand_in
    client = track_genai(client, cost_callback=callback)

    asyncio.run(client.aio.models.generate_content(model=MODEL, contents="Capital?"))
    opik.flush_tracker()

    _assert_callback_got_response_and_cost_logged(fake_backend, callback)


def test_track_genai__async_generate_content_stream__cost_callback_receives_response(
    fake_backend,
):
    callback = _RecordingCostCallback()
    client = genai.Client(api_key="test-key")
    response = _response()

    async def stand_in(**kwargs):
        async def chunks():
            yield response

        return chunks()

    client.aio.models.generate_content_stream = stand_in
    client = track_genai(client, cost_callback=callback)

    async def consume():
        stream = await client.aio.models.generate_content_stream(
            model=MODEL, contents="Capital?"
        )
        return [chunk async for chunk in stream]

    asyncio.run(consume())
    opik.flush_tracker()

    _assert_callback_got_response_and_cost_logged(fake_backend, callback)
