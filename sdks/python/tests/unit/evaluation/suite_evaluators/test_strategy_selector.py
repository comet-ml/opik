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

    @pytest.mark.parametrize(
        "model_name, expected",
        [
            (
                "anthropic/claude-sonnet-4-6",
                strategy_selector.ScoringToolStrategy.AGENTIC,
            ),
            (
                "bedrock/us.anthropic.claude-sonnet-4-6",
                strategy_selector.ScoringToolStrategy.AGENTIC,
            ),
            (
                "us.anthropic.claude-sonnet-4-6",
                strategy_selector.ScoringToolStrategy.AGENTIC,
            ),
            (
                "bedrock/converse/us.anthropic.claude-haiku-4-5-20251001-v1:0",
                strategy_selector.ScoringToolStrategy.AGENTIC,
            ),
            (
                "bedrock/global.anthropic.claude-opus-5",
                strategy_selector.ScoringToolStrategy.AGENTIC,
            ),
            (
                "openrouter/openai/gpt-5-nano",
                strategy_selector.ScoringToolStrategy.ONE_SHOT,
            ),
            (
                "someprovider/totally-unknown-model",
                strategy_selector.ScoringToolStrategy.ONE_SHOT,
            ),
        ],
    )
    def test_context_present__provider_qualified_name__routed_like_bare_id(
        self, model_name, expected
    ):
        sel = strategy_selector.HeuristicSelector()
        ctx = _fake_ctx(payload={"trace": {"id": "t"}, "spans": []})
        assert (
            sel.select(trace_tool_context=ctx, model_name=model_name, assertions=[])
            is expected
        )


class TestCapabilityLookup:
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

    @pytest.mark.parametrize("model_name", ["claude-opus-5", "claude-sonnet-5"])
    def test_fifth_generation_claude__context_window_and_agentic_flag(self, model_name):
        cap = strategy_selector._capability_for(model_name)
        assert cap.context_window == 1_000_000
        assert cap.agentic_in_auto is True

    @pytest.mark.parametrize(
        "model_name", ["claude-opus-4-7", "claude-opus-5", "claude-sonnet-5"]
    )
    def test_sampling_rejecting_claude_models__agentic_in_auto(self, model_name):
        # The agentic loop sends temperature=0, which these models refuse. It is
        # dropped by `apply_model_specific_filters` on the LiteLLM path and by
        # `drop_unsupported_sampling_params` on the native Anthropic path.
        cap = strategy_selector._capability_for(model_name)
        assert cap.agentic_in_auto is True

    def test_custom_table_with_empty_prefix__prefers_real_match(self):
        # An empty prefix matches every name, so it only applies when no
        # other entry matches, for a qualified name too.
        table = [
            model_capabilities.ModelCapability(
                "", context_window=16_000, agentic_in_auto=False
            ),
            model_capabilities.ModelCapability(
                "claude-sonnet-4-6", context_window=1_000_000, agentic_in_auto=True
            ),
        ]
        cap = strategy_selector._capability_for(
            "anthropic/claude-sonnet-4-6", capabilities=table
        )
        assert cap.model_name_prefix == "claude-sonnet-4-6"
        assert cap.context_window == 1_000_000

    def test_custom_table_empty_prefix__serves_unmatched_models(self):
        # A caller-supplied catch-all wins over DEFAULT_CAPABILITY.
        catch_all = model_capabilities.ModelCapability(
            "", context_window=250_000, agentic_in_auto=True
        )
        table = [
            catch_all,
            model_capabilities.ModelCapability(
                "claude-sonnet-4-6", context_window=1_000_000, agentic_in_auto=True
            ),
        ]
        cap = strategy_selector._capability_for(
            "some-unlisted-model", capabilities=table
        )
        assert cap is catch_all
        assert cap is not model_capabilities.DEFAULT_CAPABILITY

    def test_custom_table_without_catch_all__still_uses_default(self):
        table = [
            model_capabilities.ModelCapability(
                "claude-sonnet-4-6", context_window=1_000_000, agentic_in_auto=True
            ),
        ]
        cap = strategy_selector._capability_for(
            "some-unlisted-model", capabilities=table
        )
        assert cap is model_capabilities.DEFAULT_CAPABILITY


class TestBudgetTokens:
    @pytest.mark.parametrize(
        "model_name",
        [
            "claude-sonnet-4-6",
            "anthropic/claude-sonnet-4-6",
            "bedrock/us.anthropic.claude-sonnet-4-6",
        ],
    )
    def test_provider_qualified_name__same_budget_as_bare_id(self, model_name):
        assert strategy_selector.compute_budget_tokens(model_name) == 498_500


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
