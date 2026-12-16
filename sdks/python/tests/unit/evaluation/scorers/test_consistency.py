import itertools
import math
from unittest import mock

import pytest

from opik import evaluation, url_helpers
from opik.api_objects import opik_client
from opik.api_objects.dataset import dataset_item
from opik.evaluation import evaluation_result, metrics, test_case, test_result
from opik.evaluation.metrics import score_result
from opik.evaluation.scorers import consistency


def _trial(item_id, trial_id, value, name="equals_metric", scoring_failed=False):
    return test_result.TestResult(
        test_case=test_case.TestCase(
            trace_id=f"trace-{item_id}-{trial_id}",
            dataset_item_id=item_id,
            task_output={},
        ),
        score_results=[
            score_result.ScoreResult(
                name=name, value=value, scoring_failed=scoring_failed
            )
        ],
        trial_id=trial_id,
    )


def _trials(values_by_item):
    return [
        _trial(item_id, trial_id, value)
        for item_id, values in values_by_item.items()
        for trial_id, value in enumerate(values, start=1)
    ]


def _scores_by_name(scores):
    return {score.name: score for score in scores}


def test_flakiness__every_item_stable__zero_rate_and_spread():
    scorer = consistency.flakiness(metric_name="equals_metric")

    scores = _scores_by_name(scorer(_trials({"a": [1, 1, 1], "b": [0, 0, 0]})))

    assert scores["equals_metric_flaky_item_rate"].value == 0.0
    assert scores["equals_metric_trial_std"].value == 0.0


def test_flakiness__one_of_two_items_flips__half_the_items_are_flaky():
    scorer = consistency.flakiness(metric_name="equals_metric")

    scores = _scores_by_name(scorer(_trials({"a": [1, 0, 1], "b": [1, 1, 1]})))

    rate = scores["equals_metric_flaky_item_rate"]
    assert rate.value == 0.5
    assert rate.metadata["flaky_items"] == 1
    assert rate.metadata["items"] == 2
    # stdev([1, 0, 1]) is 1/sqrt(3); item "b" adds 0.
    assert scores["equals_metric_trial_std"].value == pytest.approx(
        (1 / math.sqrt(3)) / 2
    )


@pytest.mark.parametrize(
    "threshold, expected_rate",
    [(0.5, 1.0), (0.3, 0.0), (0.7, 0.0)],
)
def test_flakiness__threshold__decides_pass_and_fail(threshold, expected_rate):
    scorer = consistency.flakiness(metric_name="equals_metric", threshold=threshold)

    scores = _scores_by_name(scorer(_trials({"a": [0.6, 0.4]})))

    assert scores["equals_metric_flaky_item_rate"].value == expected_rate


def test_flakiness__value_equal_to_threshold__counts_as_a_pass():
    scorer = consistency.flakiness(metric_name="equals_metric", threshold=0.5)

    scores = _scores_by_name(scorer(_trials({"a": [0.5, 0.9]})))

    assert scores["equals_metric_flaky_item_rate"].value == 0.0


def test_flakiness__failed_and_non_finite_scores__left_out():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = [
        _trial("a", 1, 1.0),
        _trial("a", 2, 0.0, scoring_failed=True),
        _trial("a", 3, float("nan")),
        _trial("a", 4, 1.0),
        _trial("b", 1, 0.0),
    ]

    scores = _scores_by_name(scorer(results))

    rate = scores["equals_metric_flaky_item_rate"]
    assert rate.value == 0.0
    assert rate.metadata["items"] == 1
    assert rate.metadata["skipped_items"] == 1


def test_flakiness__other_metrics__ignored():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = _trials({"a": [1, 1]}) + [
        _trial("a", 1, 0.0, name="other_metric"),
        _trial("a", 2, 1.0, name="other_metric"),
    ]

    scores = _scores_by_name(scorer(results))

    assert scores["equals_metric_flaky_item_rate"].value == 0.0


def test_flakiness__no_item_with_two_trials__both_scores_failed():
    scorer = consistency.flakiness(metric_name="equals_metric")

    scores = scorer(_trials({"a": [1], "b": [0]}))

    assert [score.scoring_failed for score in scores] == [True, True]
    assert "trial_count" in scores[0].reason


def test_flakiness__through_compute_experiment_scores__both_scores_returned():
    results = _trials({"a": [1, 0, 1], "b": [1, 1, 1]})

    scores = evaluation_result.compute_experiment_scores(
        experiment_scoring_functions=[
            consistency.flakiness(metric_name="equals_metric")
        ],
        test_results=results,
    )

    assert [score.name for score in scores] == [
        "equals_metric_flaky_item_rate",
        "equals_metric_trial_std",
    ]
    assert all(not score.scoring_failed for score in scores)


@pytest.mark.parametrize(
    "kwargs",
    [
        {"metric_name": ""},
        {"metric_name": "   "},
        {"metric_name": None},
        {"metric_name": "equals_metric", "threshold": True},
        {"metric_name": "equals_metric", "threshold": float("nan")},
        {"metric_name": "equals_metric", "threshold": "0.5"},
    ],
)
def test_flakiness__invalid_arguments__raise_value_error(kwargs):
    with pytest.raises(ValueError):
        consistency.flakiness(**kwargs)


def _mock_dataset(items, runs_per_item):
    dataset = mock.MagicMock(
        spec=[
            "__internal_api__stream_items_as_dataclasses__",
            "id",
            "dataset_items_count",
            "get_version_info",
            "get_execution_policy",
            "project_name",
            "get_evaluators",
        ]
    )
    dataset.name = "the-dataset-name"
    dataset.dataset_items_count = None
    dataset.get_version_info.return_value = None
    dataset.project_name = None
    dataset.get_execution_policy.return_value = {
        "runs_per_item": runs_per_item,
        "pass_threshold": 1,
    }
    dataset.get_evaluators.return_value = []
    dataset.__internal_api__stream_items_as_dataclasses__.return_value = iter(items)
    return dataset


def test_flakiness__evaluate_with_trial_count__flags_the_item_that_flips(
    fake_backend,
):
    dataset = _mock_dataset(
        [
            dataset_item.DatasetItem(
                id="stable-item", input={"message": "hello"}, reference="hello"
            ),
            dataset_item.DatasetItem(
                id="flaky-item", input={"message": "bye"}, reference="bye"
            ),
        ],
        runs_per_item=3,
    )
    flaky_answers = itertools.cycle(["bye", "not bye"])

    def task(item):
        if item["input"]["message"] == "hello":
            return {"output": "hello"}
        return {"output": next(flaky_answers)}

    created_experiment = mock.Mock()
    created_experiment.prompts = None
    with (
        mock.patch.object(
            opik_client.Opik,
            "create_experiment",
            mock.Mock(return_value=created_experiment),
        ),
        mock.patch.object(
            url_helpers, "get_experiment_url_by_id", mock.Mock(return_value="any_url")
        ),
    ):
        result = evaluation.evaluate(
            dataset=dataset,
            task=task,
            experiment_name="the-experiment-name",
            scoring_metrics=[metrics.Equals()],
            task_threads=1,
            trial_count=3,
            experiment_scoring_functions=[
                consistency.flakiness(metric_name="equals_metric")
            ],
        )

    scores = _scores_by_name(result.experiment_scores)
    rate = scores["equals_metric_flaky_item_rate"]
    assert rate.value == 0.5
    assert rate.metadata["items"] == 2
    assert scores["equals_metric_trial_std"].value == pytest.approx(
        (1 / math.sqrt(3)) / 2
    )
