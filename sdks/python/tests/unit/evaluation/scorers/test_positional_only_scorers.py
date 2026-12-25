from datetime import datetime, timezone

import pytest

import opik
from opik.evaluation.metrics import score_result
from opik.evaluation.scorers import scorer_wrapper_metric
from opik.message_processing.emulation import models


@pytest.mark.parametrize(
    "positional_only", [False, True], ids=["normal", "positional_only"]
)
def test_evaluate_on_dict_items__scorer_signature_order__correct_score(
    fake_backend, positional_only
):
    def task(item):
        return {"output": "available"}

    def exact(dataset_item, task_outputs):
        return score_result.ScoreResult(
            name="exact",
            value=float(dataset_item["expected"] == task_outputs["output"]),
        )

    if positional_only:

        def scorer(task_outputs, dataset_item, /):
            return exact(dataset_item, task_outputs)
    else:

        def scorer(task_outputs, dataset_item):
            return exact(dataset_item, task_outputs)

    result = opik.evaluate_on_dict_items(
        items=[{"expected": "available"}],
        task=task,
        scoring_functions=[scorer],
        scoring_threads=1,
    )
    assert result.test_results[0].score_results == [
        score_result.ScoreResult(name="exact", value=1.0)
    ]


def _task_span():
    return models.SpanModel(
        id="task",
        source="sdk",
        start_time=datetime.now(timezone.utc),
        spans=[
            models.SpanModel(
                id="tool",
                source="sdk",
                start_time=datetime.now(timezone.utc),
                name="lookup_product",
                type="tool",
            )
        ],
    )


@pytest.mark.parametrize(
    "positional_only", [False, True], ids=["normal", "positional_only"]
)
@pytest.mark.parametrize("has_span", [True, False], ids=["span", "no_span"])
def test_score__trajectory_scorer_signature__correct_score(positional_only, has_span):
    def tool_used(task_span):
        return score_result.ScoreResult(
            name="tool_used",
            value=float(
                task_span is not None
                and any(span.name == "lookup_product" for span in task_span.spans)
            ),
        )

    if positional_only:

        def scorer(task_span, /):
            return tool_used(task_span)
    else:

        def scorer(task_span):
            return tool_used(task_span)

    metric = scorer_wrapper_metric.ScorerWrapperMetricTaskSpan(
        scorer=scorer, name="tool_used", track=False
    )
    result = metric.score(
        dataset_item={"product": "book"},
        task_outputs={"output": "available"},
        task_span=_task_span() if has_span else None,
    )
    assert result == score_result.ScoreResult(name="tool_used", value=float(has_span))


def test_score__positional_and_keyword_only_scorer_with_kwargs__receives_inputs():
    task_span = _task_span()
    original_item = {"product": "book"}
    original_output = {"output": "available"}
    received = {}

    def scorer(task_span, /, *, dataset_item, **kwargs):
        received.update(task_span=task_span, dataset_item=dataset_item, **kwargs)
        return score_result.ScoreResult(name="mixed", value=1.0)

    metric = scorer_wrapper_metric.ScorerWrapperMetricTaskSpan(
        scorer=scorer, name="mixed", track=False
    )

    assert metric.score(
        dataset_item=original_item,
        task_outputs=original_output,
        task_span=task_span,
    ) == score_result.ScoreResult(name="mixed", value=1.0)
    assert received == {
        "task_span": task_span,
        "dataset_item": original_item,
        "task_outputs": original_output,
    }
