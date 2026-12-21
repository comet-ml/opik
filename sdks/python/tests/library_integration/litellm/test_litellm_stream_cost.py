"""Runs offline: `mock_response` makes LiteLLM stream a canned response and
`fake_backend` captures what Opik would log."""

import litellm
import pytest

import opik
from opik.integrations.litellm import track_completion

from ... import llm_constants

MODEL = llm_constants.LITELLM_DEEPSEEK_CHAT
MESSAGES = [{"role": "user", "content": "What is 6 times 7?"}]


def test_litellm_completion_stream__model_priced_under_provider_prefix__cost_logged(
    fake_backend,
):
    stream = track_completion()(litellm.completion)(
        model=MODEL,
        messages=MESSAGES,
        stream=True,
        stream_options={"include_usage": True},
        mock_response="42",
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]
    prompt_cost, completion_cost = litellm.cost_per_token(
        model=MODEL,
        prompt_tokens=span.usage["prompt_tokens"],
        completion_tokens=span.usage["completion_tokens"],
    )

    assert span.total_cost == pytest.approx(prompt_cost + completion_cost)


def test_litellm_completion_stream__no_usage__cost_not_logged(fake_backend):
    stream = track_completion()(litellm.completion)(
        model=MODEL,
        messages=MESSAGES,
        stream=True,
        mock_response="42",
    )
    for _ in stream:
        pass

    opik.flush_tracker()

    span = fake_backend.trace_trees[0].spans[0]

    assert span.usage is None
    assert span.total_cost is None
