from typing import Any, Dict, Iterator, List

import pytest
from langchain_core.language_models import fake_chat_models
from langchain_core.messages import AIMessage

from opik.integrations.langchain import OpikTracer
from opik.integrations.langchain.provider_usage_extractors import usage_extractor
from ...testlib import ANY_BUT_NONE, SpanModel, TraceModel, assert_equal

MODEL = "llama3.2:3b"


class _FakeChatOllama(fake_chat_models.GenericFakeChatModel):
    # Reports the same LangSmith params and usage_metadata as langchain_ollama's
    # ChatOllama, so the test needs neither the package nor an Ollama server.
    def _get_ls_params(self, stop: Any = None, **kwargs: Any) -> Dict[str, Any]:
        return {
            "ls_provider": "ollama",
            "ls_model_name": MODEL,
            "ls_model_type": "chat",
        }


def _messages() -> Iterator[AIMessage]:
    while True:
        yield AIMessage(
            content="Hello there!",
            usage_metadata={"input_tokens": 30, "output_tokens": 4, "total_tokens": 34},
        )


def test_langchain__chat_ollama_is_used__model_provider_and_usage_are_logged(
    fake_backend,
):
    llm = _FakeChatOllama(messages=_messages())
    callback = OpikTracer()

    llm.invoke("Say hi in 3 words.", config={"callbacks": [callback]})
    callback.flush()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="_FakeChatOllama",
        project_name="Default Project",
        input=ANY_BUT_NONE,
        output=ANY_BUT_NONE,
        metadata=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="_FakeChatOllama",
                input=ANY_BUT_NONE,
                output=ANY_BUT_NONE,
                metadata=ANY_BUT_NONE,
                type="llm",
                end_time=ANY_BUT_NONE,
                project_name="Default Project",
                last_updated_at=ANY_BUT_NONE,
                source="sdk",
                model=MODEL,
                provider="ollama",
                usage={
                    "prompt_tokens": 30,
                    "completion_tokens": 4,
                    "total_tokens": 34,
                    "original_usage.prompt_tokens": 30,
                    "original_usage.completion_tokens": 4,
                    "original_usage.total_tokens": 34,
                },
                spans=[],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def _ollama_llm_run(generation_info: Dict[str, Any]) -> Dict[str, Any]:
    # Shape of an `OllamaLLM` (text completion) run: no message, so no
    # usage_metadata, only Ollama's own counters in the generation info.
    return {
        "serialized": {"id": ["langchain_ollama", "llms", "OllamaLLM"], "kwargs": {}},
        "extra": {
            "metadata": {
                "ls_provider": "ollama",
                "ls_model_name": MODEL,
                "ls_model_type": "llm",
            }
        },
        "outputs": {
            "llm_output": None,
            "generations": [[{"text": "1, 2, 3", "generation_info": generation_info}]],
        },
    }


def test_try_extract_provider_usage_data__ollama_llm_counters__usage_is_extracted():
    run_dict = _ollama_llm_run(
        {"model": MODEL, "done": True, "prompt_eval_count": 29, "eval_count": 8}
    )

    info = usage_extractor.try_extract_provider_usage_data(run_dict)

    assert info is not None
    assert info.provider == "ollama"
    assert info.model == MODEL
    assert info.usage is not None
    assert info.usage.prompt_tokens == 29
    assert info.usage.completion_tokens == 8
    assert info.usage.total_tokens == 37


@pytest.mark.parametrize(
    "generations",
    [
        pytest.param([], id="no_generations"),
        pytest.param([[{"text": "", "generation_info": None}]], id="no_info"),
        pytest.param(
            [[{"text": "", "generation_info": {"done": True}}]], id="no_counts"
        ),
    ],
)
def test_try_extract_provider_usage_data__ollama_run_without_usage__model_is_kept(
    generations: List[Any],
):
    run_dict = _ollama_llm_run({})
    run_dict["outputs"]["generations"] = generations

    info = usage_extractor.try_extract_provider_usage_data(run_dict)

    assert info is not None
    assert info.provider == "ollama"
    assert info.model == MODEL
    assert info.usage is None
