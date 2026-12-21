"""langchain-google-genai adds the thoughts tokens into output_tokens, while
langchain-google-vertexai reports only the candidates tokens there.

Opik maps that usage onto Gemini's own fields, where candidates excludes the
thoughts, so each provider's thoughts must be counted exactly once.
"""

import pytest

from opik.integrations.langchain.provider_usage_extractors import (
    google_generative_ai_usage_extractor,
    vertexai_usage_extractor,
)


def _run(provider, output_tokens, output_token_details):
    usage_metadata = {
        "input_tokens": 1000,
        "output_tokens": output_tokens,
        "total_tokens": 3000,
        "input_token_details": {"cache_read": 0},
    }
    if output_token_details is not None:
        usage_metadata["output_token_details"] = output_token_details
    return {
        "serialized": {},
        "extra": {
            "metadata": {"ls_provider": provider, "ls_model_name": "gemini-2.5-flash"}
        },
        "outputs": {"generations": [[{"message": {"usage_metadata": usage_metadata}}]]},
    }


EXTRACTORS = [
    pytest.param(
        google_generative_ai_usage_extractor.GoogleGenerativeAIUsageExtractor(),
        "google_genai",
        2000,
        id="google-genai",
    ),
    pytest.param(
        vertexai_usage_extractor.VertexAIUsageExtractor(),
        "google_vertexai",
        200,
        id="vertexai",
    ),
]


@pytest.mark.parametrize("extractor, provider, output_tokens", EXTRACTORS)
def test_gemini_usage__langchain_thoughts_tokens__counted_once(
    extractor, provider, output_tokens
):
    usage = extractor.get_llm_usage_info(
        _run(provider, output_tokens, {"reasoning": 1800})
    ).usage

    assert usage.provider_usage.candidates_token_count == 200
    assert usage.provider_usage.thoughts_token_count == 1800
    assert usage.completion_tokens == 2000
    assert usage.total_tokens == 3000


@pytest.mark.parametrize("extractor, provider, output_tokens", EXTRACTORS)
def test_gemini_usage__no_output_details__candidates_unchanged(
    extractor, provider, output_tokens
):
    usage = extractor.get_llm_usage_info(_run(provider, output_tokens, None)).usage

    assert usage.provider_usage.candidates_token_count == output_tokens
    assert usage.completion_tokens == output_tokens
