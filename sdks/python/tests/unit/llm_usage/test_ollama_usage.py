import pytest

from opik.llm_usage import build_opik_usage, build_opik_usage_from_unknown_provider
from opik.llm_usage.ollama_usage import OllamaUsage
from opik.llm_usage.unknown_usage import UnknownUsage
from opik.types import LLMProvider


def test_ollama_usage_creation__happyflow():
    usage = OllamaUsage.from_original_usage_dict(
        {"prompt_eval_count": 29, "eval_count": 8}
    )
    assert usage.prompt_eval_count == 29
    assert usage.eval_count == 8


def test_ollama_usage__to_backend_compatible_flat_dict__happyflow():
    usage = OllamaUsage.from_original_usage_dict(
        {"prompt_eval_count": 29, "eval_count": 8}
    )
    assert usage.to_backend_compatible_flat_dict("original_usage") == {
        "original_usage.prompt_eval_count": 29,
        "original_usage.eval_count": 8,
    }


def test_ollama_usage__neither_counter__error_is_raised():
    with pytest.raises(ValueError):
        OllamaUsage.from_original_usage_dict({"prompt_tokens": 10})


def test_build_opik_usage__ollama_provider__produces_opik_usage():
    opik_usage = build_opik_usage(
        provider=LLMProvider.OLLAMA,
        usage={"prompt_eval_count": 29, "eval_count": 8},
    )
    assert opik_usage.prompt_tokens == 29
    assert opik_usage.completion_tokens == 8
    assert opik_usage.total_tokens == 37
    assert isinstance(opik_usage.provider_usage, OllamaUsage)


@pytest.mark.parametrize(
    "usage",
    [
        pytest.param({"eval_count": 8}, id="key_omitted"),
        pytest.param({"prompt_eval_count": None, "eval_count": 8}, id="key_none"),
    ],
)
def test_build_opik_usage__ollama_prompt_cached__total_is_not_guessed(usage):
    # Ollama leaves prompt_eval_count out when the whole prompt was cached.
    opik_usage = build_opik_usage(provider=LLMProvider.OLLAMA, usage=usage)
    assert opik_usage.prompt_tokens is None
    assert opik_usage.completion_tokens == 8
    assert opik_usage.total_tokens is None


@pytest.mark.parametrize(
    "usage,expected_completion_tokens",
    [
        pytest.param(
            {"prompt_tokens": 10, "completion_tokens": 5}, 5, id="openai_like"
        ),
        pytest.param({"eval_count": 8}, None, id="lone_eval_count"),
        pytest.param({"prompt_eval_count": 29}, None, id="lone_prompt_eval_count"),
    ],
)
def test_build_opik_usage_from_unknown_provider__not_ollama_shaped__kept_as_unknown(
    usage, expected_completion_tokens
):
    opik_usage = build_opik_usage_from_unknown_provider(usage)
    assert opik_usage is not None
    assert isinstance(opik_usage.provider_usage, UnknownUsage)
    assert opik_usage.completion_tokens == expected_completion_tokens


@pytest.mark.parametrize(
    "usage,expected_prompt_tokens,expected_total_tokens",
    [
        pytest.param({"prompt_eval_count": 29, "eval_count": 8}, 29, 37, id="both"),
        pytest.param(
            {"prompt_eval_count": None, "eval_count": 8}, None, None, id="prompt_cached"
        ),
    ],
)
def test_build_opik_usage_from_unknown_provider__ollama_usage_dump__counters_mapped(
    usage, expected_prompt_tokens, expected_total_tokens
):
    # The shape OllamaUsage.model_dump() gives, e.g. when a custom provider name
    # is set on the span.
    opik_usage = build_opik_usage_from_unknown_provider(usage)
    assert opik_usage is not None
    assert isinstance(opik_usage.provider_usage, OllamaUsage)
    assert opik_usage.prompt_tokens == expected_prompt_tokens
    assert opik_usage.completion_tokens == 8
    assert opik_usage.total_tokens == expected_total_tokens
