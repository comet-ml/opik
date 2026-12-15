from __future__ import annotations

import inspect
import logging

import pytest
from opik.evaluation.metrics.score_result import ScoreResult

from opik_optimizer.core import evaluation
from opik_optimizer.metrics import MultiMetricObjective, SpanDuration


def test_create_metric_class_exposes_task_span_for_span_metrics() -> None:
    objective = MultiMetricObjective(
        metrics=[SpanDuration(target=6.0, name="duration")],
        weights=[1.0],
        name="objective",
    )

    metric_wrapper = evaluation._create_metric_class(objective)

    assert "task_span" in inspect.signature(metric_wrapper.score).parameters


def test_create_metric_class_keeps_regular_signature_for_non_span_metrics() -> None:
    def accuracy_metric(dataset_item: dict[str, object], llm_output: str) -> float:
        _ = dataset_item, llm_output
        return 1.0

    metric_wrapper = evaluation._create_metric_class(accuracy_metric)

    assert "task_span" not in inspect.signature(metric_wrapper.score).parameters


def test_create_metric_class_forwards_task_span_to_callable_metric() -> None:
    def span_callable_metric(
        dataset_item: dict[str, object],
        llm_output: str,
        task_span: object | None = None,
    ) -> float:
        _ = llm_output
        assert "task_span" in dataset_item
        assert dataset_item["task_span"] == task_span
        return 1.0 if task_span is not None else 0.0

    metric_wrapper = evaluation._create_metric_class(span_callable_metric)

    result = metric_wrapper.score(llm_output="ok", task_span={"id": "span-1"})
    assert isinstance(result, ScoreResult)
    assert result.value == pytest.approx(1.0)
    assert result.scoring_failed is False


def test_multi_metric_objective_forwards_task_span_to_callable_metric() -> None:
    span = object()

    def span_metric(
        dataset_item: dict[str, object],
        llm_output: str,
        *,
        task_span: object | None = None,
    ) -> float:
        return float(task_span is span and dataset_item["task_span"] is span)

    def output_metric(dataset_item: dict[str, object], llm_output: str) -> float:
        return float(llm_output == "ok")

    objective = MultiMetricObjective(
        metrics=[span_metric, output_metric], weights=[0.75, 0.25]
    )
    results = evaluation._create_metric_class(objective).score(
        llm_output="ok", task_span=span
    )

    assert isinstance(results, list)
    combined, span_score, output_score = results
    assert not any(score.scoring_failed for score in results)
    assert combined.value == pytest.approx(1.0)
    assert span_score.value == pytest.approx(1.0)
    assert output_score.value == pytest.approx(1.0)


def _failed_score(reason: str = "judge failed") -> ScoreResult:
    return ScoreResult(
        name="objective",
        value=0.0,
        scoring_failed=True,
        reason=reason,
    )


def test_validate_objective_scores_only_logs_when_all_items_failed(
    caplog: pytest.LogCaptureFixture,
) -> None:
    # Per-evaluation, even a total (all-items) failure only logs — it must NOT
    # raise. The pass/fail decision is made once at the end in build_final_result
    # against the best prompt, so a single all-failed attempt no longer aborts
    # the whole run (see test_scoring_health for that end-of-run check).
    scores = [_failed_score(), _failed_score(), _failed_score()]

    with caplog.at_level(logging.WARNING):
        evaluation._validate_objective_scores(scores, objective_metric_name="objective")

    assert "failed on 3/3" in caplog.text
