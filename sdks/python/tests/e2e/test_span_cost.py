import httpx
import openai

import opik
from opik import opik_context
from opik.integrations.openai import track_openai
from ..testlib import generate_project_name

PROJECT_NAME = generate_project_name("e2e", __name__)

VIDEO_MODEL = "sora-2"


def _openai_client_returning_queued_video(seconds: str) -> openai.OpenAI:
    video = {
        "id": "video_123",
        "object": "video",
        "created_at": 1,
        "model": VIDEO_MODEL,
        "status": "queued",
        "progress": 0,
        "prompt": "A cat on a skateboard",
        "seconds": seconds,
        "size": "1280x720",
    }
    transport = httpx.MockTransport(lambda request: httpx.Response(200, json=video))
    return openai.OpenAI(
        api_key="fake-api-key", http_client=httpx.Client(transport=transport)
    )


def test_openai_videos_create__tracked__video_span_has_estimated_cost(
    opik_client: opik.Opik,
):
    wrapped_client = track_openai(
        openai_client=_openai_client_returning_queued_video(seconds="8")
    )

    @opik.track
    def generate_video() -> str:
        wrapped_client.videos.create(
            model=VIDEO_MODEL, prompt="A cat on a skateboard", seconds="8"
        )
        return opik_context.get_current_trace_data().id

    trace_id = generate_video()
    opik.flush_tracker()

    spans = opik_client.search_spans(
        project_name=PROJECT_NAME,
        trace_id=trace_id,
        wait_for_at_least=2,
        wait_for_timeout=10,
    )
    [video_span] = [span for span in spans if span.model == VIDEO_MODEL]

    # Only "above zero": the built-in prices are synced from LiteLLM, so the
    # exact sora-2 rate can change without this integration breaking.
    assert video_span.total_estimated_cost is not None
    assert video_span.total_estimated_cost > 0
