import asyncio
from unittest import mock

import pytest

from opik.evaluation.metrics import AnswerRelevance
from opik.evaluation.metrics.llm_judges.answer_relevance import templates
from opik.evaluation.models import base_model


@pytest.mark.parametrize("with_context", [True, False], ids=["context", "no_context"])
@pytest.mark.parametrize("configuration", ["none", "empty", "custom"])
@pytest.mark.parametrize("is_async", [False, True], ids=["sync", "async"])
def test_answer_relevance__few_shot_examples_configuration__judge_messages(
    with_context, configuration, is_async
):
    model = mock.Mock(spec=base_model.OpikBaseModel)
    response = {
        "role": "assistant",
        "content": '{"answer_relevance_score": 0.7, "reason": "Synthetic judge output"}',
    }
    model.generate_chat_completion.return_value = response
    model.agenerate_chat_completion.return_value = response

    default_with_context = templates.FEW_SHOT_EXAMPLES_WITH_CONTEXT[0]
    default_no_context = templates.FEW_SHOT_EXAMPLES_NO_CONTEXT[0]
    defaults = default_with_context if with_context else default_no_context
    default_title = defaults["title"]
    custom_title = "Custom calibration example"
    inactive_title = "Example for the other context mode"
    options = {
        "few_shot_examples": [{**default_with_context, "title": inactive_title}],
        "few_shot_examples_no_context": [
            {**default_no_context, "title": inactive_title}
        ],
    }
    selected_option = (
        "few_shot_examples" if with_context else "few_shot_examples_no_context"
    )
    options[selected_option] = {
        "none": None,
        "empty": [],
        "custom": [{**defaults, "title": custom_title}],
    }[configuration]

    metric = AnswerRelevance(model=model, track=False, require_context=False, **options)
    kwargs = {
        "input": "Is the synthetic catalog item available?",
        "output": "The item is available.",
        "context": ["The synthetic catalog says available."] if with_context else None,
    }

    if is_async:
        result = asyncio.run(metric.ascore(**kwargs))
        model.generate_chat_completion.assert_not_called()
        model.agenerate_chat_completion.assert_called_once()
        messages = model.agenerate_chat_completion.call_args.kwargs["messages"]
    else:
        result = metric.score(**kwargs)
        model.generate_chat_completion.assert_called_once()
        model.agenerate_chat_completion.assert_not_called()
        messages = model.generate_chat_completion.call_args.kwargs["messages"]

    assert result.value == 0.7
    assert result.reason == "Synthetic judge output"
    system_content = messages[0]["content"]
    assert kwargs["input"] in messages[1]["content"]
    assert (default_title in system_content) == (configuration == "none")
    assert (custom_title in system_content) == (configuration == "custom")
    assert inactive_title not in system_content
