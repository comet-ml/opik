import json
from unittest import mock

import pytest

from opik.evaluation.suite_evaluators.agentic import loop
from opik.evaluation.suite_evaluators.llm_judge import metric as llm_judge_metric


def _judge_with_model():
    with mock.patch(
        "opik.evaluation.suite_evaluators.llm_judge.metric.models_factory.get",
        return_value=mock.MagicMock(),
    ):
        return llm_judge_metric.LLMJudge(assertions=["a"], track=False)


def test_suite_budget_is_much_larger_than_online_default():
    assert loop.MAX_TOOL_CALL_ROUNDS == 10
    assert loop.SUITE_MAX_TOOL_CALL_ROUNDS > loop.MAX_TOOL_CALL_ROUNDS


def test_llm_judge_defaults_to_the_online_round_budget():
    judge = _judge_with_model()

    with mock.patch(
        "opik.evaluation.suite_evaluators.agentic.judge.AgenticLLMJudge"
    ) as agentic_cls:
        judge._score_agentic(ctx=object(), assertions=["a"])

    assert agentic_cls.call_args.kwargs["max_rounds"] == loop.MAX_TOOL_CALL_ROUNDS


def test_set_max_tool_rounds_is_passed_to_the_agentic_judge():
    judge = _judge_with_model()
    judge.set_max_tool_rounds(loop.SUITE_MAX_TOOL_CALL_ROUNDS)

    with mock.patch(
        "opik.evaluation.suite_evaluators.agentic.judge.AgenticLLMJudge"
    ) as agentic_cls:
        judge._score_agentic(ctx=object(), assertions=["a"])

    assert agentic_cls.call_args.kwargs["max_rounds"] == loop.SUITE_MAX_TOOL_CALL_ROUNDS


def test_set_max_tool_rounds_rejects_zero():
    judge = _judge_with_model()

    with pytest.raises(ValueError):
        judge.set_max_tool_rounds(0)


def test_each_round_tells_the_model_how_much_budget_is_left():
    model = mock.MagicMock()
    model.generate_chat_completion.side_effect = [
        {
            "content": None,
            "tool_calls": [
                {"id": "c1", "function": {"name": "search", "arguments": "{}"}}
            ],
        },
        {
            "content": None,
            "tool_calls": [
                {
                    "id": "v1",
                    "function": {
                        "name": loop.VERDICT_TOOL_NAME,
                        "arguments": json.dumps({"findings": []}),
                    },
                }
            ],
        },
    ]
    registry = mock.MagicMock()
    registry.specs.return_value = []
    registry.execute.return_value = "tool result"

    from pydantic import BaseModel

    class Schema(BaseModel):
        findings: list = []

    loop.run_agentic_judge(
        model=model,
        system_prompt="system",
        user_prompt="user",
        wrapup_instruction="wrap up",
        registry=registry,
        ctx=object(),
        response_format=Schema,
        max_rounds=3,
    )

    second_call_messages = model.generate_chat_completion.call_args_list[1].kwargs[
        "messages"
    ]
    notes = [
        m["content"]
        for m in second_call_messages
        if m.get("role") == "user" and "Tool budget" in str(m.get("content"))
    ]
    assert notes == [
        "Tool budget: 1 of 3 rounds used, 2 left. Call submit_verdict once every "
        "assertion is decided."
    ]
