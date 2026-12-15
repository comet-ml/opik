from __future__ import annotations

import random
from typing import Any

import pytest
from opik.evaluation.metrics.score_result import ScoreResult

from opik_optimizer.utils.candidate_selection import objective_score, select_candidate


def objective(dataset_item: dict[str, Any], llm_output: str) -> list[ScoreResult]:
    """Return a diagnostic score next to the objective, named after this function."""
    correct = llm_output == dataset_item["expected"]
    return [
        ScoreResult(name="diagnostic", value=0.2 if correct else 0.9),
        ScoreResult(name="objective", value=0.7 if correct else 0.1),
    ]


def test_select_candidate_best_by_metric() -> None:
    def metric(dataset_item: dict[str, Any], llm_output: str) -> float:
        _ = dataset_item
        return 1.0 if llm_output == "good" else 0.0

    result = select_candidate(
        candidates=["bad", "good"],
        policy="best_by_metric",
        metric=metric,
        dataset_item={"id": "1"},
        candidate_logprobs=None,
        rng=random.Random(0),
    )

    assert result.output == "good"
    assert result.policy == "best_by_metric"
    assert result.chosen_index == 1
    assert result.candidate_scores == [0.0, 1.0]


@pytest.mark.parametrize("expected", ["left", "right"])
def test_select_candidate_best_by_metric_ranks_a_score_list_by_its_objective(
    expected: str,
) -> None:
    # The wrong candidate has the higher diagnostic (0.9 > 0.7); only the
    # objective, the result named after the metric, may rank candidates.
    result = select_candidate(
        candidates=["left", "right"],
        policy="best_by_metric",
        metric=objective,
        dataset_item={"id": "1", "expected": expected},
        candidate_logprobs=None,
        rng=random.Random(0),
    )

    assert result.output == expected
    assert result.chosen_index == ["left", "right"].index(expected)
    assert result.candidate_scores == [
        0.7 if candidate == expected else 0.1 for candidate in ["left", "right"]
    ]


def test_select_candidate_best_by_metric_never_ranks_by_a_diagnostic_alone() -> None:
    def metric(dataset_item: dict[str, Any], llm_output: str) -> list[ScoreResult]:
        _ = dataset_item
        return [ScoreResult(name="diagnostic", value=0.9 if llm_output == "b" else 0.2)]

    result = select_candidate(
        candidates=["a", "b"],
        policy="best_by_metric",
        metric=metric,
        dataset_item={"id": "1"},
        candidate_logprobs=None,
        rng=random.Random(0),
    )

    # No result is named after the metric, so neither candidate has an
    # objective score: both rank as unscored and the first is kept.
    assert result.candidate_scores == [0.0, 0.0]
    assert result.output == "a"


@pytest.mark.parametrize(
    "metric_value,expected",
    [
        (0.5, 0.5),
        (1, 1.0),
        (True, 1.0),
        (ScoreResult(name="any_name", value=0.4), 0.4),
        (ScoreResult(name="objective", value=None), None),  # type: ignore[arg-type]
        (
            [
                ScoreResult(name="d", value=0.9),
                ScoreResult(name="objective", value=0.3),
            ],
            0.3,
        ),
        (
            [
                ScoreResult(name="objective", value=0.3),
                ScoreResult(name="objective", value=0.8),
            ],
            0.3,
        ),
        ([ScoreResult(name="d", value=0.9)], None),
        ([], None),
        ([ScoreResult(name="objective", value=None)], None),  # type: ignore[arg-type]
    ],
)
def test_objective_score(metric_value: Any, expected: float | None) -> None:
    assert objective_score(metric_value, "objective") == expected


def test_objective_score_reads_a_score_attribute_and_needs_a_name_for_lists() -> None:
    class Scored:
        score = 0.6

    assert objective_score(Scored(), "objective") == 0.6
    assert objective_score([ScoreResult(name="objective", value=0.3)], None) is None


def test_select_candidate_concat() -> None:
    result = select_candidate(
        candidates=["a", "b"],
        policy="concat",
        metric=None,
        dataset_item=None,
        candidate_logprobs=None,
        rng=random.Random(0),
    )

    assert result.output == "a\n\nb"
    assert result.chosen_index is None


def test_select_candidate_max_logprob_falls_back() -> None:
    def metric(dataset_item: dict[str, Any], llm_output: str) -> float:
        _ = dataset_item
        return 1.0 if llm_output == "good" else 0.0

    result = select_candidate(
        candidates=["bad", "good"],
        policy="max_logprob",
        metric=metric,
        dataset_item={"id": "1"},
        candidate_logprobs=None,
        rng=random.Random(0),
    )

    assert result.output == "good"
    assert result.policy == "best_by_metric"
