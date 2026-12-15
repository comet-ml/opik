"""Unit tests for the Gemini (genai) streamed-response aggregator.

The aggregator folds the chunks of a ``generate_content_stream`` call back
into a single ``GenerateContentResponse`` that is logged as the span output.
"""

import logging

import pytest
from google import genai
from google.genai import types as genai_types

import opik
from opik.integrations.genai import (
    generations_aggregators,
    opik_tracker,
    stream_wrappers,
)


def _response(
    parts=None, usage=None, model_version="gemini-2.0-flash", content_none=False
):
    if content_none:
        candidates = [{"finish_reason": "STOP"}]
    elif parts is not None:
        candidates = [
            {
                "content": {"role": "model", "parts": parts},
                "finish_reason": "STOP",
            }
        ]
    else:
        candidates = []
    payload = {"candidates": candidates}
    if usage is not None:
        payload["usage_metadata"] = usage
    if model_version is not None:
        payload["model_version"] = model_version
    return genai_types.GenerateContentResponse.model_validate(payload)


def _function_call_part(city):
    return genai_types.Part(
        function_call=genai_types.FunctionCall(name="get_weather", args={"city": city})
    )


def _function_call_chunk(city):
    return _response(
        [{"function_call": {"name": "get_weather", "args": {"city": city}}}]
    )


@pytest.mark.parametrize(
    "chunks, expected_parts, expected_usage_total, expected_model_version",
    [
        pytest.param(
            [_response([{"text": "Hel"}]), _response([{"text": "lo"}])],
            [genai_types.Part(text="Hello")],
            None,
            "gemini-2.0-flash",
            id="text_split_across_chunks__concatenated",
        ),
        pytest.param(
            [
                _response([{"text": "Checking "}]),
                _function_call_chunk("Paris"),
                _response([{"text": "done"}]),
            ],
            [
                genai_types.Part(text="Checking "),
                _function_call_part("Paris"),
                genai_types.Part(text="done"),
            ],
            None,
            "gemini-2.0-flash",
            id="function_call_between_text_chunks__kept_in_order",
        ),
        pytest.param(
            [_response([{"text": "Hi"}]), _function_call_chunk("Paris")],
            [genai_types.Part(text="Hi"), _function_call_part("Paris")],
            None,
            "gemini-2.0-flash",
            id="function_call_in_last_chunk__not_overwritten_by_text",
        ),
        pytest.param(
            [
                _response(
                    [
                        {"text": "first "},
                        {
                            "function_call": {
                                "name": "get_weather",
                                "args": {"city": "Paris"},
                            }
                        },
                        {"text": "second"},
                    ]
                )
            ],
            [
                genai_types.Part(text="first "),
                _function_call_part("Paris"),
                genai_types.Part(text="second"),
            ],
            None,
            "gemini-2.0-flash",
            id="text_after_function_call_in_same_chunk__kept",
        ),
        pytest.param(
            [_function_call_chunk("Paris"), _function_call_chunk("Tokyo")],
            [_function_call_part("Paris"), _function_call_part("Tokyo")],
            None,
            "gemini-2.0-flash",
            id="parallel_function_calls_in_separate_chunks__both_kept_in_order",
        ),
        pytest.param(
            [
                _response([{"text": "think A ", "thought": True}]),
                _response([{"text": "think B", "thought": True}]),
                _response([{"text": "answer"}]),
            ],
            [
                genai_types.Part(text="think A think B", thought=True),
                genai_types.Part(text="answer"),
            ],
            None,
            "gemini-2.0-flash",
            id="thought_parts_across_chunks__merged",
        ),
        pytest.param(
            [
                _response([{"text": "thinking", "thought": True}]),
                _response([{"text": "answer"}]),
            ],
            [
                genai_types.Part(text="thinking", thought=True),
                genai_types.Part(text="answer"),
            ],
            None,
            "gemini-2.0-flash",
            id="thought_text_next_to_plain_text__not_merged",
        ),
        pytest.param(
            [
                _response([{"text": "Hi"}]),
                _response([{"text": " there", "thought_signature": b"signature"}]),
                _response([{"text": "!"}]),
            ],
            [
                genai_types.Part(text="Hi"),
                genai_types.Part(text=" there", thought_signature=b"signature"),
                genai_types.Part(text="!"),
            ],
            None,
            "gemini-2.0-flash",
            id="text_part_with_thought_signature__not_merged_into_plain_text",
        ),
        pytest.param(
            [
                _response([{"text": "Hello"}]),
                _response(
                    parts=None,
                    usage={
                        "prompt_token_count": 10,
                        "candidates_token_count": 5,
                        "total_token_count": 15,
                    },
                ),
            ],
            [genai_types.Part(text="Hello")],
            15,
            "gemini-2.0-flash",
            id="usage_only_last_chunk__earlier_parts_kept",
        ),
        pytest.param(
            [
                _response([{"text": "a"}], model_version="gemini-2.0-flash"),
                _response([{"text": "b"}], model_version="gemini-2.5-flash"),
            ],
            [genai_types.Part(text="ab")],
            None,
            "gemini-2.5-flash",
            id="metadata__comes_from_last_chunk",
        ),
        pytest.param(
            [_response([{"text": "Hello"}]), _response(content_none=True)],
            [genai_types.Part(text="Hello")],
            None,
            "gemini-2.0-flash",
            id="last_chunk_first_candidate_content_none__earlier_parts_kept",
        ),
        pytest.param(
            [],
            None,
            None,
            None,
            id="empty_stream__empty_response",
        ),
    ],
)
def test_aggregate_response_content_items__streamed_chunks__aggregated_response(
    chunks, expected_parts, expected_usage_total, expected_model_version
):
    aggregated = generations_aggregators.aggregate_response_content_items(chunks)

    if expected_parts is None:
        assert not aggregated.candidates
    else:
        assert aggregated.candidates[0].content.parts == expected_parts
    if expected_usage_total is None:
        assert aggregated.usage_metadata is None
    else:
        assert aggregated.usage_metadata.total_token_count == expected_usage_total
    assert aggregated.model_version == expected_model_version


def _stream_chunks():
    return [
        _response([{"text": "Checking "}]),
        _function_call_chunk("Paris"),
        _function_call_chunk("Tokyo"),
        _response(
            parts=None,
            usage={
                "prompt_token_count": 10,
                "candidates_token_count": 5,
                "total_token_count": 15,
            },
        ),
    ]


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "is_async",
    [
        pytest.param(False, id="generate_content_stream"),
        pytest.param(True, id="aio_generate_content_stream"),
    ],
)
async def test_track_genai__streamed_parallel_function_calls__span_output_has_all_parts_in_order(
    fake_backend, is_async
):
    client = genai.Client(api_key="fake")

    if is_async:

        async def fake_generate_content_stream(**kwargs):
            async def stream():
                for chunk in _stream_chunks():
                    yield chunk

            return stream()

        client.aio.models.generate_content_stream = fake_generate_content_stream
    else:
        client.models.generate_content_stream = lambda **kwargs: iter(_stream_chunks())

    client = opik_tracker.track_genai(client)

    if is_async:
        stream = await client.aio.models.generate_content_stream(
            model="gemini-2.0-flash",
            contents="Weather in Paris and Tokyo?",
        )
        chunks = [chunk async for chunk in stream]
    else:
        chunks = list(
            client.models.generate_content_stream(
                model="gemini-2.0-flash",
                contents="Weather in Paris and Tokyo?",
            )
        )
    opik.flush_tracker()

    assert len(chunks) == 4
    assert len(fake_backend.trace_trees) == 1
    span = fake_backend.trace_trees[0].spans[0]
    parts = span.output["candidates"][0]["content"]["parts"]
    # The span output serializes every part field, unset ones as None.
    parts = [
        {
            key: (
                {k: v for k, v in value.items() if v is not None}
                if isinstance(value, dict)
                else value
            )
            for key, value in part.items()
            if value is not None
        }
        for part in parts
    ]
    assert parts == [
        {"text": "Checking "},
        {
            "function_call": {
                "name": "get_weather",
                "args": {"city": "Paris"},
            }
        },
        {
            "function_call": {
                "name": "get_weather",
                "args": {"city": "Tokyo"},
            }
        },
    ]
    assert span.usage["prompt_tokens"] == 10
    assert span.usage["completion_tokens"] == 5
    assert span.usage["total_tokens"] == 15


def test_track_genai__empty_generate_content_stream__span_logged_without_usage_error(
    fake_backend, caplog
):
    client = genai.Client(api_key="fake")
    client.models.generate_content_stream = lambda **kwargs: iter([])
    client = opik_tracker.track_genai(client)

    with caplog.at_level(logging.ERROR):
        chunks = list(
            client.models.generate_content_stream(
                model="gemini-2.0-flash",
                contents="Weather in Paris?",
            )
        )
        opik.flush_tracker()

    assert chunks == []
    assert "Failed to log token usage" not in caplog.text
    assert len(fake_backend.trace_trees) == 1
    span = fake_backend.trace_trees[0].spans[0]
    assert not span.usage


def _raising_aggregator(items):
    raise RuntimeError("aggregation failed")


def test_wrap_sync_iterator__aggregator_raises__stream_unaffected_and_output_none():
    callback_kwargs = {}
    chunks = _stream_chunks()

    wrapped = stream_wrappers.wrap_sync_iterator(
        stream=iter(chunks),
        span_to_end=None,
        trace_to_end=None,
        generations_aggregator=_raising_aggregator,
        finally_callback=lambda **kwargs: callback_kwargs.update(kwargs),
    )

    assert list(wrapped) == chunks
    assert callback_kwargs["output"] is None
    assert callback_kwargs["error_info"] is None


@pytest.mark.asyncio
async def test_wrap_async_iterator__aggregator_raises__stream_unaffected_and_output_none():
    callback_kwargs = {}
    chunks = _stream_chunks()

    async def stream():
        for chunk in chunks:
            yield chunk

    wrapped = stream_wrappers.wrap_async_iterator(
        stream=stream(),
        span_to_end=None,
        trace_to_end=None,
        generations_aggregator=_raising_aggregator,
        finally_callback=lambda **kwargs: callback_kwargs.update(kwargs),
    )

    assert [chunk async for chunk in wrapped] == chunks
    assert callback_kwargs["output"] is None
    assert callback_kwargs["error_info"] is None
