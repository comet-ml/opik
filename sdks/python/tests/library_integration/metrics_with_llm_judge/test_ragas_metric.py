import asyncio
from typing import Any, List

import pydantic
import pytest
from langchain_core.language_models import chat_models
from langchain_core.messages import AIMessage, BaseMessage
from langchain_core.outputs import ChatGeneration, ChatResult
from ragas import llms as ragas_llms
from ragas import metrics as ragas_metrics

from opik import exceptions
from opik.evaluation import metrics


class _RecordingChatModel(chat_models.BaseChatModel):
    prompts: List[str] = []

    @property
    def _llm_type(self) -> str:
        return "recording-fake"

    def _generate(
        self, messages: List[BaseMessage], *args: Any, **kwargs: Any
    ) -> ChatResult:
        self.prompts.append("\n".join(str(message.content) for message in messages))
        message = AIMessage(content='{"reason": "ok", "verdict": 1}')
        return ChatResult(generations=[ChatGeneration(message=message)])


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

    if is_async:
        result = asyncio.run(wrapper.ascore(**arguments))
    else:
        result = wrapper.score(**arguments)

    assert result.value == 1
    assert len(chat_model.prompts) == 1
    prompt = chat_model.prompts[0]
    assert "sentinel-input" in prompt
    assert "sentinel-output" in prompt
    assert "sentinel-reference" in prompt
    assert "sentinel-unrelated" not in prompt


def test_ragas_metric_wrapper__optional_fields_not_supplied__scored_without_them():
    chat_model = _RecordingChatModel()
    wrapper = _aspect_critic_wrapper(chat_model)

    result = wrapper.score(output="sentinel-output")

    assert result.value == 1
    assert len(chat_model.prompts) == 1
    assert "sentinel-output" in chat_model.prompts[0]
    assert "reference" not in chat_model.prompts[0]


def test_ragas_metric_wrapper__required_field_missing__error_raised():
    wrapper = metrics.RagasMetricWrapper(
        ragas_metric=ragas_metrics.ExactMatch(), track=False
    )

    with pytest.raises(exceptions.ScoreMethodMissingArguments):
        wrapper.score(output="sentinel-output")


def test_ragas_metric_wrapper__optional_field_wrong_type__validation_error_raised():
    wrapper = _aspect_critic_wrapper(_RecordingChatModel())

    with pytest.raises(pydantic.ValidationError):
        wrapper.score(output="sentinel-output", reference=["a"])
