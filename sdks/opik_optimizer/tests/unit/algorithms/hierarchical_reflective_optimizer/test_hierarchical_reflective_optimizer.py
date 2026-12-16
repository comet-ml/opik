# mypy: disable-error-code=no-untyped-def

from unittest.mock import MagicMock

import pytest
from opik.evaluation import test_case, test_result
from opik.evaluation.evaluation_result import EvaluationResult
from opik.evaluation.metrics.score_result import ScoreResult

from opik_optimizer import (
    ChatPrompt,
    HierarchicalReflectiveOptimizer,
    OptimizationResult,
)
from opik_optimizer.algorithms.hierarchical_reflective_optimizer.types import (
    FailureMode,
    HierarchicalRootCauseAnalysis,
)
from tests.unit.fixtures import make_two_prompt_bundle


def _mock_experiment_result(score: float) -> MagicMock:
    # spec=EvaluationResult so isinstance(..., EvaluationResult) holds — the
    # baseline/candidate code paths gate on that type, and a bare MagicMock would
    # otherwise fall through to float() coercion (== 1.0) and trip perfect-score
    # early-stop. The score itself is supplied directly by the callers that need
    # it, so the objective name is left unmatched (baseline reads back 0.0 here).
    score_result = MagicMock(value=score)
    test_result = MagicMock(score_results=[score_result])
    return MagicMock(spec=EvaluationResult, test_results=[test_result])


def _evaluation_result(score: float, metric_name: str) -> EvaluationResult:
    item_result = test_result.TestResult(
        test_case=test_case.TestCase(
            trace_id="trace", dataset_item_id="item", task_output={}
        ),
        score_results=[ScoreResult(name=metric_name, value=score)],
        trial_id=0,
    )
    return EvaluationResult(
        experiment_id="experiment",
        dataset_id="dataset",
        experiment_name=None,
        test_results=[item_result],
        experiment_url=None,
        trial_count=1,
    )


class TestHierarchicalReflectiveOptimizerOptimizePrompt:
    def test_single_prompt_returns_chat_prompt(
        self,
        mock_optimization_context,
        monkeypatch,
        simple_chat_prompt,
        mock_dataset,
        sample_dataset_items,
        sample_metric,
    ) -> None:
        mock_optimization_context()

        optimizer = HierarchicalReflectiveOptimizer(
            model="gpt-4o-mini", verbose=0, seed=42
        )
        prompt = simple_chat_prompt
        dataset = mock_dataset(
            sample_dataset_items, name="test-dataset", dataset_id="dataset-123"
        )

        eval_scores = iter([0.5, 0.6, 0.7, 0.85])

        def mock_evaluate(**kwargs):
            score = next(eval_scores, 0.85)
            if kwargs.get("return_evaluation_result"):
                return _mock_experiment_result(score)
            return score

        monkeypatch.setattr(optimizer, "evaluate_prompt", mock_evaluate)

        analysis = HierarchicalRootCauseAnalysis(
            total_test_cases=5,
            num_batches=1,
            unified_failure_modes=[
                FailureMode(
                    name="Test", description="Test failure", root_cause="Test cause"
                )
            ],
            synthesis_notes="Test",
        )
        monkeypatch.setattr(
            optimizer,
            "_hierarchical_root_cause_analysis",
            lambda evaluation_result: analysis,
        )

        def mock_generate_and_evaluate(**kwargs):
            prompts = kwargs.get("best_prompts", {})
            improved = {name: p.copy() for name, p in prompts.items()}
            return improved, 0.85, _mock_experiment_result(0.85)

        monkeypatch.setattr(
            optimizer, "_generate_and_evaluate_improvement", mock_generate_and_evaluate
        )

        result = optimizer.optimize_prompt(
            prompt=prompt,
            dataset=dataset,
            metric=sample_metric,
            max_trials=2,
            n_samples=2,
        )

        assert isinstance(result, OptimizationResult)
        assert isinstance(result.prompt, ChatPrompt)

    def test_dict_prompt_returns_dict(
        self,
        mock_optimization_context,
        monkeypatch,
        mock_dataset,
        sample_dataset_items,
        sample_metric,
    ) -> None:
        mock_optimization_context()

        optimizer = HierarchicalReflectiveOptimizer(
            model="gpt-4o-mini", verbose=0, seed=42
        )
        prompts = make_two_prompt_bundle()
        dataset = mock_dataset(
            sample_dataset_items, name="test-dataset", dataset_id="dataset-123"
        )

        eval_scores = iter([0.5, 0.6, 0.7, 0.85])

        def mock_evaluate(**kwargs):
            score = next(eval_scores, 0.85)
            if kwargs.get("return_evaluation_result"):
                return _mock_experiment_result(score)
            return score

        monkeypatch.setattr(optimizer, "evaluate_prompt", mock_evaluate)

        analysis = HierarchicalRootCauseAnalysis(
            total_test_cases=5,
            num_batches=1,
            unified_failure_modes=[
                FailureMode(
                    name="Test", description="Test failure", root_cause="Test cause"
                )
            ],
            synthesis_notes="Test",
        )
        monkeypatch.setattr(
            optimizer,
            "_hierarchical_root_cause_analysis",
            lambda evaluation_result: analysis,
        )

        def mock_generate_and_evaluate(**kwargs):
            prompts_arg = kwargs.get("best_prompts", {})
            improved = {name: p.copy() for name, p in prompts_arg.items()}
            return improved, 0.85, _mock_experiment_result(0.85)

        monkeypatch.setattr(
            optimizer, "_generate_and_evaluate_improvement", mock_generate_and_evaluate
        )

        result = optimizer.optimize_prompt(
            prompt=prompts,
            dataset=dataset,
            metric=sample_metric,
            max_trials=2,
            n_samples=2,
        )

        assert isinstance(result, OptimizationResult)
        assert isinstance(result.prompt, dict)


class TestHierarchicalReflectiveOptimizerCounters:
    def test_respects_max_trials_and_records_history(
        self,
        mock_optimization_context,
        monkeypatch: pytest.MonkeyPatch,
        simple_chat_prompt,
        mock_dataset,
        sample_dataset_items,
        sample_metric,
    ) -> None:
        mock_optimization_context()
        dataset = mock_dataset(
            sample_dataset_items, name="test-dataset", dataset_id="dataset-123"
        )
        optimizer = HierarchicalReflectiveOptimizer(model="gpt-4o-mini", verbose=0)
        prompt = simple_chat_prompt

        monkeypatch.setattr(
            optimizer,
            "evaluate_prompt",
            lambda **kwargs: _mock_experiment_result(0.1)
            if kwargs.get("return_evaluation_result")
            else 0.1,
        )

        analysis = HierarchicalRootCauseAnalysis(
            total_test_cases=1,
            num_batches=1,
            unified_failure_modes=[
                FailureMode(
                    name="Failure",
                    description="desc",
                    root_cause="cause",
                )
            ],
            synthesis_notes="Test",
        )
        monkeypatch.setattr(
            optimizer,
            "_hierarchical_root_cause_analysis",
            lambda evaluation_result: analysis,
        )

        improvement_calls: list[int] = []

        def fake_generate_and_evaluate_improvement(**kwargs):
            improvement_calls.append(kwargs.get("attempt", 0))
            prompts_arg = kwargs.get("best_prompts", {})
            improved = {name: p.copy() for name, p in prompts_arg.items()}
            return improved, 0.2, _mock_experiment_result(0.2)

        monkeypatch.setattr(
            optimizer,
            "_generate_and_evaluate_improvement",
            fake_generate_and_evaluate_improvement,
        )

        result = optimizer.optimize_prompt(
            prompt=prompt,
            dataset=dataset,
            metric=sample_metric,
            max_trials=1,
        )

        assert len(improvement_calls) == 1
        assert result.details["trials_completed"] == 1
        assert len(result.history) == 1
        assert result.history[0]["trials_completed"] == 1

    def test_optimize_prompt__after_a_stopped_run__runs_its_trials(
        self,
        mock_optimization_context,
        monkeypatch: pytest.MonkeyPatch,
        simple_chat_prompt,
        mock_dataset,
        sample_dataset_items,
        sample_metric,
    ) -> None:
        """A run that stops sets the stop flag; the next optimize_prompt on the
        same optimizer must still run its trials."""
        mock_optimization_context()
        dataset = mock_dataset(
            sample_dataset_items, name="test-dataset", dataset_id="dataset-123"
        )
        optimizer = HierarchicalReflectiveOptimizer(model="gpt-4o-mini", verbose=0)

        monkeypatch.setattr(
            optimizer,
            "evaluate_prompt",
            lambda **kwargs: _mock_experiment_result(0.5)
            if kwargs.get("return_evaluation_result")
            else 0.5,
        )
        analysis = HierarchicalRootCauseAnalysis(
            total_test_cases=1,
            num_batches=1,
            unified_failure_modes=[
                FailureMode(name="Failure", description="desc", root_cause="cause")
            ],
            synthesis_notes="Test",
        )
        monkeypatch.setattr(
            optimizer,
            "_hierarchical_root_cause_analysis",
            lambda evaluation_result: analysis,
        )

        improvement_calls: list[int] = []

        def no_better_candidate(**kwargs):
            # A candidate that does not beat the baseline, so the failure mode
            # is retried and the next attempt finds max_trials reached, which
            # sets the stop flag.
            improvement_calls.append(kwargs.get("attempt", 0))
            prompts_arg = kwargs.get("best_prompts", {})
            same = {name: p.copy() for name, p in prompts_arg.items()}
            return same, 0.0, _mock_experiment_result(0.0)

        monkeypatch.setattr(
            optimizer, "_generate_and_evaluate_improvement", no_better_candidate
        )

        first = optimizer.optimize_prompt(
            prompt=simple_chat_prompt,
            dataset=dataset,
            metric=sample_metric,
            max_trials=1,
        )
        assert first.details["trials_completed"] == 1
        calls_after_first = len(improvement_calls)

        second = optimizer.optimize_prompt(
            prompt=simple_chat_prompt,
            dataset=dataset,
            metric=sample_metric,
            max_trials=1,
        )

        assert len(improvement_calls) == calls_after_first + 1
        assert second.details["trials_completed"] == 1


class TestHierarchicalReflectiveOptimizerEarlyStop:
    @pytest.mark.parametrize(
        "skip_perfect_score,max_trials,improved_score,finish_reason",
        [
            (True, 5, 1.0, "perfect_score"),
            (False, 1, 0.7, "max_trials"),
            # A gain below convergence_threshold must not relabel the stop.
            (False, 1, 0.502, "max_trials"),
            # The same gain with trials left converges and keeps the winner.
            (False, 5, 0.502, "no_improvement"),
        ],
    )
    def test_winning_candidate_ends_run__returns_winning_prompt(
        self,
        mock_optimization_context,
        monkeypatch: pytest.MonkeyPatch,
        simple_chat_prompt,
        mock_dataset,
        sample_dataset_items,
        sample_metric,
        skip_perfect_score,
        max_trials,
        improved_score,
        finish_reason,
    ) -> None:
        mock_optimization_context()
        optimizer = HierarchicalReflectiveOptimizer(
            model="gpt-4o-mini", verbose=0, skip_perfect_score=skip_perfect_score
        )
        analysis = HierarchicalRootCauseAnalysis(
            total_test_cases=1,
            num_batches=1,
            unified_failure_modes=[
                FailureMode(name="Failure", description="desc", root_cause="cause")
            ],
            synthesis_notes="Test",
        )
        improved = ChatPrompt(name="test-prompt", system="Improved.", user="{question}")

        # Scored through evaluate_with_result, as in production.
        def evaluate_prompt(**kwargs):
            score = improved_score if improved in kwargs["prompt"].values() else 0.5
            return _evaluation_result(score, sample_metric.__name__)

        monkeypatch.setattr(optimizer, "evaluate_prompt", evaluate_prompt)
        monkeypatch.setattr(
            optimizer,
            "_hierarchical_root_cause_analysis",
            lambda evaluation_result: analysis,
        )
        monkeypatch.setattr(optimizer, "_improve_prompt", lambda **kwargs: None)
        monkeypatch.setattr(
            optimizer,
            "_build_improved_candidates",
            lambda response, original, best_prompts, context: [
                {name: improved for name in best_prompts}
            ],
        )

        result = optimizer.optimize_prompt(
            prompt=simple_chat_prompt,
            dataset=mock_dataset(sample_dataset_items),
            metric=sample_metric,
            max_trials=max_trials,
        )

        assert isinstance(result.prompt, ChatPrompt)
        assert result.prompt.system == "Improved."
        assert result.score == improved_score
        assert result.history[-1]["best_score"] == improved_score
        assert result.details["finish_reason"] == finish_reason
