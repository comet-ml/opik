import httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai
from opik.integrations.openai.videos import videos_create_decorator

MODEL = "sora-2"


def _video_payload(seconds: str) -> dict:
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


def _client(seconds: str) -> openai.OpenAI:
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
    # The metadata copy stays for anyone already reading it.
    assert llm_span.metadata["video_seconds"] == 8


def test_openai_videos_remix__seconds_in_response__video_seconds_logged_as_usage(
    fake_backend,
):
    wrapped_client = track_openai(openai_client=_client(seconds="12"))

    wrapped_client.videos.remix(video_id="video_000", prompt="Make it rain")

    opik.flush_tracker()

    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.usage == {"original_usage.video_duration_seconds": 12}


@pytest.mark.parametrize(
    "value, expected",
    [
        ("8", 8),
        (12, 12),
        ("4.0", 4),
        ("4.5", None),
        ("-1", None),
        ("not a number", None),
        (None, None),
        (True, None),
        (str(2**31), None),
    ],
)
def test_whole_seconds(value, expected):
    assert videos_create_decorator._whole_seconds(value) == expected
