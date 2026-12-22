"""Unit tests for LLMJudge scoring-strategy selection."""

import types

import pytest

from opik.evaluation.suite_evaluators import llm_judge
from opik.evaluation.suite_evaluators.llm_judge import (
    model_capabilities,
    strategy_selector,
)


class TestMakeSelector:
    def test_make_selector__auto__returns_heuristic(self):
        assert isinstance(
            strategy_selector.make_selector("auto"), strategy_selector.HeuristicSelector
        )

    def test_make_selector__always__returns_always_agentic(self):
        assert isinstance(
            strategy_selector.make_selector("always"), strategy_selector.AlwaysAgentic
        )

    def test_make_selector__never__returns_never_agentic(self):
        assert isinstance(
            strategy_selector.make_selector("never"), strategy_selector.NeverAgentic
        )

    def test_make_selector__passthrough_for_selector_instance(self):
        sentinel = strategy_selector.NeverAgentic()
        assert strategy_selector.make_selector(sentinel) is sentinel

    def test_make_selector__invalid_mode__raises(self):
        with pytest.raises(ValueError):
            strategy_selector.make_selector("sometimes")  # type: ignore[arg-type]


class TestSimpleSelectors:
    def test_always_agentic__regardless_of_inputs(self):
        sel = strategy_selector.AlwaysAgentic()
        assert (
            sel.select(trace_tool_context=None, model_name="x", assertions=[])
            is strategy_selector.ScoringToolStrategy.AGENTIC
        )

    def test_never_agentic__regardless_of_inputs(self):
        sel = strategy_selector.NeverAgentic()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        assert (
            sel.select(trace_tool_context=ctx, model_name="x", assertions=[])
            is strategy_selector.ScoringToolStrategy.ONE_SHOT
        )


class TestHeuristicSelector:
    @pytest.mark.parametrize(
        "model_name,expected_strategy,expected_budget",
        [
            ("anthropic/claude-sonnet-4-6", "agentic", 498_500),
            ("openai/gpt-4o", "agentic", 62_500),
            ("openrouter/openai/gpt-5", "agentic", 198_500),
            ("openai/gpt-5-nano", "one_shot", 198_500),
            ("openai/unknown", "one_shot", 6_500),
            ("unrelated/gpt-5", "one_shot", 6_500),
            ("bedrock/anthropic.claude-sonnet-4-6", "agentic", 498_500),
            ("bedrock/us.anthropic.claude-sonnet-4-6-v1:0", "agentic", 498_500),
            ("bedrock/converse/global.anthropic.claude-haiku-4-5", "agentic", 98_500),
            ("vertex_ai/claude-sonnet-4-6", "agentic", 498_500),
            ("vertex_ai/anthropic/claude-haiku-4-5", "agentic", 98_500),
            ("bedrock/us.openai.gpt-5.6-sol", "agentic", 198_500),
            ("bedrock_mantle/openai.gpt-6-luna", "one_shot", 498_500),
            ("bedrock/anthropic.claude-unknown", "one_shot", 6_500),
            ("vertex_ai/unknown-model", "one_shot", 6_500),
        ],
    )
    def test_prefixed_model__strategy_and_budget(
        self, model_name, expected_strategy, expected_budget
    ):
        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        assert (
            sel.select(trace_tool_context=ctx, model_name=model_name, assertions=[])
            == expected_strategy
        )
        assert strategy_selector.compute_budget_tokens(model_name) == expected_budget

    def test_custom_empty_prefix__does_not_block_vendor_candidate(self):
        empty = model_capabilities.ModelCapability("", 16_000, False)
        table = [empty, *model_capabilities.MODEL_CAPABILITIES]
        capability = strategy_selector._capability_for(
            "bedrock/us.anthropic.claude-sonnet-4-6", table
        )
        assert capability.model_name_prefix == "claude-sonnet-4-6"
        assert (
            strategy_selector._capability_for("totally-unknown-model", [empty])
            is model_capabilities.DEFAULT_CAPABILITY
        )

    def test_no_context__returns_one_shot(self):
        sel = strategy_selector.HeuristicSelector()
        assert (
            sel.select(trace_tool_context=None, model_name="gpt-5", assertions=[])
            is strategy_selector.ScoringToolStrategy.ONE_SHOT
        )

    def test_context_present__capable_model__returns_agentic(self):
        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        for model in ("gpt-5", "gpt-4o", "gpt-4o-mini", "claude-opus-4-7"):
            assert (
                sel.select(trace_tool_context=ctx, model_name=model, assertions=[])
                is strategy_selector.ScoringToolStrategy.AGENTIC
            ), model

    def test_context_present__opted_out_model__returns_one_shot(self):
        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        # gpt-5-nano is flagged agentic_in_auto=False because it tends
        # to ignore tool affordances (see backend SupportedJudgeProvider).
        assert (
            sel.select(trace_tool_context=ctx, model_name="gpt-5-nano", assertions=[])
            is strategy_selector.ScoringToolStrategy.ONE_SHOT
        )

    def test_context_present__default_judge_model__returns_one_shot(self):
        from opik.evaluation.suite_evaluators.llm_judge import config as judge_config

        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        assert (
            sel.select(
                trace_tool_context=ctx,
                model_name=judge_config.DEFAULT_MODEL_NAME,
                assertions=[],
            )
            is strategy_selector.ScoringToolStrategy.ONE_SHOT
        )

    def test_context_present__unknown_model__returns_one_shot(self):
        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        # Unknown models fall back to DEFAULT_CAPABILITY (agentic_in_auto=False).
        assert (
            sel.select(
                trace_tool_context=ctx,
                model_name="totally-unknown-xyz",
                assertions=[],
            )
            is strategy_selector.ScoringToolStrategy.ONE_SHOT
        )


class TestCapabilityLookup:
    def test_custom_provider_match__wins_over_bare_name(self):
        custom = model_capabilities.ModelCapability(
            "openai/gpt-5", context_window=16_000, agentic_in_auto=False
        )
        table = [*model_capabilities.MODEL_CAPABILITIES, custom]
        assert strategy_selector._capability_for("openai/gpt-5", table) is custom

    def test_capability_prefix_match__longest_wins(self):
        table = [
            model_capabilities.ModelCapability(
                "gpt-5", context_window=1, agentic_in_auto=True
            ),
            model_capabilities.ModelCapability(
                "gpt-5-nano", context_window=2, agentic_in_auto=False
            ),
        ]
        cap = strategy_selector._capability_for(
            "gpt-5-nano-2025-08-07", capabilities=table
        )
        assert cap.model_name_prefix == "gpt-5-nano"
        assert cap.agentic_in_auto is False

    def test_unknown_model__falls_back_to_default(self):
        cap = strategy_selector._capability_for("totally-unknown-model")
        assert cap is model_capabilities.DEFAULT_CAPABILITY


class TestLLMJudgeIntegration:
    @pytest.mark.skip("skipped until we have default scoring_tool_strategy='auto'")
    def test_default_strategy_is_auto(self):
        judge = llm_judge.LLMJudge(assertions=["a"], track=False)
        assert isinstance(
            judge.get_scoring_tool_strategy(), strategy_selector.HeuristicSelector
        )

    def test_string_mode_resolves_to_selector(self):
        judge = llm_judge.LLMJudge(
            assertions=["a"], track=False, scoring_tool_strategy="always"
        )
        assert isinstance(
            judge.get_scoring_tool_strategy(), strategy_selector.AlwaysAgentic
        )

    def test_custom_selector_instance_passes_through(self):
        custom = strategy_selector.NeverAgentic()
        judge = llm_judge.LLMJudge(
            assertions=["a"], track=False, scoring_tool_strategy=custom
        )
        assert judge.get_scoring_tool_strategy() is custom

    def test_set_scoring_tool_strategy__overrides_existing(self):
        judge = llm_judge.LLMJudge(
            assertions=["a"], track=False, scoring_tool_strategy="never"
        )
        judge.set_scoring_tool_strategy("always")
        assert isinstance(
            judge.get_scoring_tool_strategy(), strategy_selector.AlwaysAgentic
        )

    def test_merged__propagates_scoring_tool_strategy(self):
        a = llm_judge.LLMJudge(
            assertions=["x"], track=False, scoring_tool_strategy="always"
        )
        b = llm_judge.LLMJudge(
            assertions=["y"], track=False, scoring_tool_strategy="always"
        )
        merged = llm_judge.LLMJudge.merged([a, b])
        assert merged is not None
        assert isinstance(
            merged.get_scoring_tool_strategy(), strategy_selector.AlwaysAgentic
        )

    def test_merged__different_strategies__returns_none(self):
        a = llm_judge.LLMJudge(
            assertions=["x"], track=False, scoring_tool_strategy="always"
        )
        b = llm_judge.LLMJudge(
            assertions=["y"], track=False, scoring_tool_strategy="never"
        )
        assert llm_judge.LLMJudge.merged([a, b]) is None


def _fake_ctx(payload):
    """Build a stand-in for TraceToolContext that returns `payload` from
    `get_cached`. We avoid constructing a real one (would require an
    emulator) — the selector only depends on `trace.id` and `get_cached`.
    """
    trace = types.SimpleNamespace(id="trace-1")
    return types.SimpleNamespace(
        trace=trace,
        get_cached=lambda _ref: payload,
    )
