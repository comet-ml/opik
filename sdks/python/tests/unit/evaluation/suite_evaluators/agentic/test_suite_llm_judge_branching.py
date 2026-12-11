"""Verify LLMJudge.score routes to the agentic path iff a context is passed."""

import datetime
from unittest import mock

import pytest

from opik.evaluation.metrics import score_result
from opik.evaluation.models import base_model
from opik.evaluation.models.litellm import litellm_chat_model
from opik.evaluation.suite_evaluators import llm_judge
from opik.message_processing.emulation import (
    local_emulator_message_processor,
    models,
)

from opik.evaluation.suite_evaluators.agentic.context import TraceToolContext


def _make_judge():
    judge = llm_judge.LLMJudge(assertions=["x"], track=False)
    # Avoid real model construction; tests patch the relevant method.
    return judge


def _ctx():
    trace = models.TraceModel(
        id="t-1",
        start_time=datetime.datetime(2026, 5, 13),
        name="t",
        project_name="default",
        source="sdk",
    )
    emulator = local_emulator_message_processor.LocalEmulatorMessageProcessor(
        active=True
    )
    return TraceToolContext(
        trace=trace, spans=[], parent_by_child={}, emulator=emulator
    )


def test_score__without_context__uses_one_shot_path():
    judge = _make_judge()
    with (
        mock.patch.object(
            judge,
            "_generate_and_parse",
            return_value=[score_result.ScoreResult(name="x", value=True, reason="ok")],
        ) as one_shot,
        mock.patch.object(judge, "_score_agentic") as agentic,
    ):
        results = judge.score(input="i", output="o")
        assert one_shot.called
        assert not agentic.called
        assert results[0].name == "x"


def test_score__auto_strategy_with_context__routes_to_agentic_path(monkeypatch):
    # The default judge model ran one-shot under `auto` when a per-model
    # table decided; `auto` now reads the trace for every model. LiteLLM
    # 1.101.0+ sends gpt-6 tool calls to the Responses API.
    monkeypatch.setattr(
        litellm_chat_model.importlib.metadata, "version", lambda _: "1.101.0"
    )
    judge = llm_judge.LLMJudge(
        assertions=["x"],
        track=False,
        model=llm_judge.DEFAULT_MODEL_NAME,
        scoring_tool_strategy="auto",
    )
    ctx = _ctx()
    expected = [score_result.ScoreResult(name="x", value=False, reason="r")]
    with (
        mock.patch.object(judge, "_score_agentic", return_value=expected) as agentic,
        mock.patch.object(judge, "_generate_and_parse") as one_shot,
    ):
        results = judge.score(input="i", output="o", trace_tool_context=ctx)
        assert agentic.called
        assert not one_shot.called
        assert results == expected


def test_score__auto_strategy_model_without_tools__raises_a_clear_error():
    judge = llm_judge.LLMJudge(
        assertions=["x"], track=False, scoring_tool_strategy="auto"
    )
    judge._model = mock.Mock(supported_features=base_model.ModelFeatures(tools=False))
    with (
        mock.patch.object(judge, "_score_agentic") as agentic,
        pytest.raises(ValueError, match="has no tool calling"),
    ):
        judge.score(input="i", output="o", trace_tool_context=_ctx())
    assert not agentic.called


def test_score__model_without_tools_while_reasoning__scores_one_shot():
    judge = llm_judge.LLMJudge(
        assertions=["x"], track=False, scoring_tool_strategy="auto"
    )
    judge._model = mock.Mock(
        supported_features=base_model.ModelFeatures(tools_with_reasoning=False)
    )
    with (
        mock.patch.object(judge, "_score_agentic") as agentic,
        mock.patch.object(judge, "_generate_and_parse", return_value=[]) as one_shot,
    ):
        judge.score(input="i", output="o", trace_tool_context=_ctx())
    assert not agentic.called
    assert one_shot.called


def test_agentic_retry_policy__empty_llm_response__retries_then_propagates():
    """Agentic scoring retries empty responses like the one-shot path."""
    from opik import exceptions
    from opik.evaluation.suite_evaluators.agentic import judge as agentic_judge

    calls = {"empty": 0, "auth": 0}

    @agentic_judge._RETRY_POLICY
    def raises_empty():
        calls["empty"] += 1
        raise exceptions.EmptyLLMResponseError("no content, no tool calls")

    @agentic_judge._RETRY_POLICY
    def raises_auth():
        calls["auth"] += 1
        raise exceptions.BaseLLMError("AuthenticationError: missing key")

    with pytest.raises(exceptions.EmptyLLMResponseError):
        raises_empty()
    with pytest.raises(exceptions.BaseLLMError):
        raises_auth()

    assert calls["empty"] == 3, "empty responses are transient and retried"
    assert calls["auth"] == 1, "permanent failures are not retried"
