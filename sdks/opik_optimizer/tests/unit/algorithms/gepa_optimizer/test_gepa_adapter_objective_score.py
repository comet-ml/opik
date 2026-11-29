# mypy: disable-error-code=no-untyped-def
"""GEPA pass@k must rank candidates by the objective when a metric returns a list.

A metric may return several ScoreResults; the objective is the one named after
the metric function, as in the SDK evaluator. A diagnostic next to it must not
choose the candidate or become the GEPA score.
"""

from collections import Counter
from types import SimpleNamespace
from typing import Any
from unittest.mock import MagicMock

import pytest
from opik.evaluation.metrics.score_result import ScoreResult

from opik_optimizer.algorithms.gepa_optimizer import adapter as adapter_module
from opik_optimizer.algorithms.gepa_optimizer.adapter import OpikGEPAAdapter
from opik_optimizer.algorithms.gepa_optimizer.types import OpikDataInst
from tests.unit.fixtures.builders import make_mock_dataset


def objective(dataset_item: dict[str, Any], llm_output: str) -> list[ScoreResult]:
    correct = llm_output == dataset_item["expected"]
    return [
        ScoreResult(name="diagnostic", value=0.2 if correct else 0.9),
        ScoreResult(name="objective", value=0.7 if correct else 0.1),
    ]


ROWS = [
    {"id": "r1", "question": "q1", "answer": "left", "expected": "left"},
    {"id": "r2", "question": "q2", "answer": "right", "expected": "right"},
]


def _make_adapter(
    monkeypatch, candidates: list[str], metric: Any = objective
) -> tuple[OpikGEPAAdapter, Counter]:
    context = MagicMock()
    context.extra_params = {}
    context.should_stop = False
    adapter = OpikGEPAAdapter(
        base_prompts={},
        agent=MagicMock(),
        optimizer=MagicMock(),
        context=context,
        metric=metric,
        dataset=make_mock_dataset(ROWS),
        experiment_config=None,
        validation_dataset=None,
        gepa_val_item_ids=None,
    )
    collections: Counter = Counter()

    def collect(prompt_variants: Any, dataset_item: dict[str, Any]) -> list[str]:
        collections[dataset_item["question"]] += 1
        return list(candidates)

    monkeypatch.setattr(adapter, "_collect_candidates", collect)
    monkeypatch.setattr(
        adapter, "_rebuild_prompts_from_candidate", lambda candidate: ({}, [])
    )
    monkeypatch.setattr(
        adapter_module,
        "prepare_experiment_config",
        lambda **kwargs: {"project_name": "test"},
    )
    return adapter, collections


def _fake_sdk_evaluation(monkeypatch, rows: list[dict[str, Any]]) -> list[Any]:
    """Run the task and metric per row the way the SDK evaluator does."""
    recorded: list[Any] = []

    def evaluate_with_result(**kwargs: Any) -> tuple[float, Any]:
        test_results = []
        for row in rows:
            task_output = kwargs["evaluated_task"](row)
            score_results = kwargs["metric"](row, task_output["llm_output"])
            recorded.append(score_results)
            test_results.append(
                SimpleNamespace(
                    test_case=SimpleNamespace(
                        dataset_item_id=row["id"], task_output=task_output
                    ),
                    score_results=score_results,
                )
            )
        return 0.0, SimpleNamespace(test_results=test_results)

    monkeypatch.setattr(
        adapter_module.task_evaluator, "evaluate_with_result", evaluate_with_result
    )
    return recorded


def _batch(rows: list[dict[str, Any]]) -> list[OpikDataInst]:
    return [
        OpikDataInst(
            input_text=row["question"],
            answer=row["answer"],
            additional_context={},
            opik_item=row,
        )
        for row in rows
    ]


@pytest.mark.parametrize("candidates", [["left", "right"], ["right", "left"]])
def test_sdk_path_selects_and_scores_by_the_objective(monkeypatch, candidates) -> None:
    adapter, collections = _make_adapter(monkeypatch, candidates)
    recorded = _fake_sdk_evaluation(monkeypatch, ROWS)

    result = adapter.evaluate(_batch(ROWS), candidate={}, capture_traces=False)

    assert result.outputs == [{"output": "left"}, {"output": "right"}]
    assert result.scores == [0.7, 0.7]
    # One candidate collection per row: no fallback rerun of the batch.
    assert collections == {"q1": 1, "q2": 1}
    # The evaluator path completed for every row, with both of the metric's
    # results for each selected output.
    assert [[score.name for score in scores] for scores in recorded] == [
        ["diagnostic", "objective"],
        ["diagnostic", "objective"],
    ]


@pytest.mark.parametrize("candidates", [["left", "right"], ["right", "left"]])
def test_local_path_selects_and_scores_by_the_objective(
    monkeypatch, candidates
) -> None:
    # Rows without IDs take the adapter's local evaluation path.
    rows = [{key: value for key, value in row.items() if key != "id"} for row in ROWS]
    adapter, collections = _make_adapter(monkeypatch, candidates)
    evaluate_with_result = MagicMock()
    monkeypatch.setattr(
        adapter_module.task_evaluator, "evaluate_with_result", evaluate_with_result
    )

    result = adapter.evaluate(_batch(rows), candidate={}, capture_traces=False)

    evaluate_with_result.assert_not_called()
    assert result.outputs == [{"output": "left"}, {"output": "right"}]
    assert result.scores == [0.7, 0.7]
    assert collections == {"q1": 1, "q2": 1}


def negative_or_missing(
    dataset_item: dict[str, Any], llm_output: str
) -> list[ScoreResult]:
    """A negative objective for one output; no objective at all for the other."""
    _ = dataset_item
    if llm_output == "unscored":
        return [ScoreResult(name="diagnostic", value=0.9)]
    return [ScoreResult(name="negative_or_missing", value=-0.5)]


@pytest.mark.parametrize("candidates", [["scored", "unscored"], ["unscored", "scored"]])
def test_sdk_and_local_paths_agree_when_an_objective_is_missing(
    monkeypatch, candidates
) -> None:
    # A missing objective ranks as 0.0 on both paths, so the two paths pick
    # the same output and report the same score.
    adapter, collections = _make_adapter(
        monkeypatch, candidates, metric=negative_or_missing
    )
    _fake_sdk_evaluation(monkeypatch, ROWS)
    sdk = adapter.evaluate(_batch(ROWS), candidate={}, capture_traces=False)
    # The SDK path itself chose: no fallback rerun of the batch.
    assert collections == {"q1": 1, "q2": 1}

    rows = [{key: value for key, value in row.items() if key != "id"} for row in ROWS]
    adapter, _ = _make_adapter(monkeypatch, candidates, metric=negative_or_missing)
    local = adapter.evaluate(_batch(rows), candidate={}, capture_traces=False)

    assert sdk.outputs == local.outputs == [{"output": "unscored"}] * 2
    assert sdk.scores == local.scores == [0.0, 0.0]
