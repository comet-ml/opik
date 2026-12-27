import asyncio
from typing import Any, List

import pydantic
import pytest
from langchain_core import messages as langchain_messages
from langchain_core import outputs
from langchain_core.language_models import chat_models
from ragas import llms as ragas_llms
from ragas import metrics as ragas_metrics

from opik import exceptions
from opik.evaluation import metrics
from opik.evaluation.metrics import score_result


class _RecordingChatModel(chat_models.BaseChatModel):
    prompts: List[str] = []

    @property
    def _llm_type(self) -> str:
        return "recording-fake"

    def _generate(
        self, messages: List[langchain_messages.BaseMessage], *args: Any, **kwargs: Any
    ) -> outputs.ChatResult:
        self.prompts.append("\n".join(str(message.content) for message in messages))
        message = langchain_messages.AIMessage(content='{"reason": "ok", "verdict": 1}')
        return outputs.ChatResult(generations=[outputs.ChatGeneration(message=message)])


def _aspect_critic_wrapper(
    chat_model: _RecordingChatModel,
) -> metrics.RagasMetricWrapper:
    return metrics.RagasMetricWrapper(
        ragas_metric=ragas_metrics.AspectCritic(
            name="aspect_critic",
            definition="Is the submission correct?",
            llm=ragas_llms.LangchainLLMWrapper(chat_model),
        ),
        track=False,
    )


def _score(
    wrapper: metrics.RagasMetricWrapper, is_async: bool, **kwargs: Any
) -> score_result.ScoreResult:
    if is_async:
        return asyncio.run(wrapper.ascore(**kwargs))
    return wrapper.score(**kwargs)


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_ragas_metric_wrapper__optional_fields_supplied__passed_to_judge(is_async):
    chat_model = _RecordingChatModel()
    wrapper = _aspect_critic_wrapper(chat_model)
    arguments = {
        "input": "sentinel-input",
        "output": "sentinel-output",
        "reference": "sentinel-reference",
        "unrelated_field": "sentinel-unrelated",
    }

    result = _score(wrapper, is_async, **arguments)

    assert result.value == 1
    assert len(chat_model.prompts) == 1
    prompt = chat_model.prompts[0]
    assert "sentinel-input" in prompt
    assert "sentinel-output" in prompt
    assert "sentinel-reference" in prompt
    assert "sentinel-unrelated" not in prompt


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_ragas_metric_wrapper__optional_fields_not_supplied__scored_without_them(
    is_async,
):
    chat_model = _RecordingChatModel()
    wrapper = _aspect_critic_wrapper(chat_model)

    result = _score(wrapper, is_async, output="sentinel-output")

    assert result.value == 1
    assert len(chat_model.prompts) == 1
    assert "sentinel-output" in chat_model.prompts[0]
    assert "reference" not in chat_model.prompts[0]


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_ragas_metric_wrapper__required_field_missing__error_raised(is_async):
    wrapper = metrics.RagasMetricWrapper(
        ragas_metric=ragas_metrics.ExactMatch(), track=False
    )

    with pytest.raises(exceptions.ScoreMethodMissingArguments):
        _score(wrapper, is_async, output="sentinel-output")


@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_ragas_metric_wrapper__optional_field_wrong_type__validation_error_raised(
    is_async,
):
    wrapper = _aspect_critic_wrapper(_RecordingChatModel())

    with pytest.raises(pydantic.ValidationError):
        _score(wrapper, is_async, output="sentinel-output", reference=["a"])
