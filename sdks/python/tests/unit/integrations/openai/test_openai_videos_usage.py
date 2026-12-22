from typing import Any, Dict, Optional

import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

MODEL = "sora-2"


def _video_payload(seconds: Optional[str]) -> Dict[str, Any]:
    return {
        "id": "video_123",
        "object": "video",
        "created_at": 1,
        "model": MODEL,
        "status": "queued",
        "progress": 0,
        "prompt": "A cat on a skateboard",
        "seconds": seconds,
        "size": "1280x720",
    }


def _client(seconds: Optional[str]) -> openai.OpenAI:
    transport = httpx.MockTransport(
        lambda request: httpx.Response(200, json=_video_payload(seconds))
    )
    return openai.OpenAI(
        api_key="fake-api-key", http_client=httpx.Client(transport=transport)
    )


def test_openai_videos_create__seconds_in_response__video_seconds_logged_as_usage(
    fake_backend,
):
    wrapped_client = track_openai(openai_client=_client(seconds="8"))

    wrapped_client.videos.create(
        model=MODEL, prompt="A cat on a skateboard", seconds="8"
    )

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.type == "llm"
    assert llm_span.provider == "openai"
    assert llm_span.usage == {"original_usage.video_duration_seconds": 8}
    assert llm_span.metadata["video_seconds"] == 8


def test_openai_videos_remix__seconds_in_response__video_seconds_logged_as_usage(
    fake_backend,
):
    wrapped_client = track_openai(openai_client=_client(seconds="12"))

    wrapped_client.videos.remix(video_id="video_000", prompt="Make it rain")

    opik.flush_tracker()

    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.usage == {"original_usage.video_duration_seconds": 12}


def test_openai_videos_create__seconds_with_zero_fraction__video_seconds_logged_as_usage(
    fake_backend,
):
    wrapped_client = track_openai(openai_client=_client(seconds="4.0"))

    wrapped_client.videos.create(model=MODEL, prompt="A cat on a skateboard")

    opik.flush_tracker()

    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.usage == {"original_usage.video_duration_seconds": 4}


@pytest.mark.parametrize("seconds", ["4.5", "-1", "not a number", str(2**31), None])
def test_openai_videos_create__seconds_not_a_whole_number_in_range__usage_not_logged(
    fake_backend, seconds
):
    wrapped_client = track_openai(openai_client=_client(seconds=seconds))

    wrapped_client.videos.create(model=MODEL, prompt="A cat on a skateboard")

    opik.flush_tracker()

    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.usage is None
    assert "video_seconds" not in llm_span.metadata
