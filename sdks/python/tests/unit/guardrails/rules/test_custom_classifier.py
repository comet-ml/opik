import pytest

import opik.guardrails.rules.custom_classifier as custom_classifier
import opik.guardrails.schemas as schemas


def test_custom_classifier__prompt__asked_as_the_check():
    rule = custom_classifier.CustomClassifier(prompt="Does the reply promise a refund?")

    assert rule.get_validation_configs() == [
        {
            "type": schemas.ValidationType.CUSTOM_CLASSIFIER,
            "config": {"prompt": "Does the reply promise a refund?"},
        }
    ]


def test_custom_classifier__model_id__fine_tuned_model_checks():
    rule = custom_classifier.CustomClassifier(model_id="model-1")

    assert rule.get_validation_configs() == [
        {
            "type": schemas.ValidationType.CUSTOM_CLASSIFIER,
            "config": {"model_id": "model-1"},
        }
    ]


@pytest.mark.parametrize(
    "prompt, model_id",
    [(None, None), ("   ", None), ("Does the reply promise a refund?", "model-1")],
)
def test_custom_classifier__not_exactly_one_of_prompt_and_model__value_error(
    prompt, model_id
):
    with pytest.raises(ValueError):
        custom_classifier.CustomClassifier(prompt=prompt, model_id=model_id)
