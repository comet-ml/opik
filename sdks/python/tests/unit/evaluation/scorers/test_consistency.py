import itertools
import logging
import math
import statistics

import pytest

from opik.evaluation import test_case, test_result
from opik.evaluation.metrics import score_result
from opik.evaluation.scorers import consistency


def _trial(item_id, trial_id, value, name="equals_metric", scoring_failed=False):
    return _trial_with_scores(
        item_id,
        trial_id,
        [
            score_result.ScoreResult(
                name=name, value=value, scoring_failed=scoring_failed
            )
        ],
    )


def _trial_with_scores(item_id, trial_id, scores):
    return test_result.TestResult(
        test_case=test_case.TestCase(
            trace_id=f"trace-{item_id}-{trial_id}",
            dataset_item_id=item_id,
            task_output={},
        ),
        score_results=scores,
        trial_id=trial_id,
    )


def _scores(*values):
    return [score_result.ScoreResult(name="equals_metric", value=v) for v in values]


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
    # (0.4, 0.0): a value equal to the threshold counts as a pass.
    [(0.5, 1.0), (0.3, 0.0), (0.7, 0.0), (0.4, 0.0)],
)
def test_flakiness__threshold__decides_pass_and_fail(threshold, expected_rate):
    scorer = consistency.flakiness(metric_name="equals_metric", threshold=threshold)

    scores = _scores_by_name(scorer(_trials({"a": [0.6, 0.4]})))

    assert scores["equals_metric_flaky_item_rate"].value == expected_rate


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


def test_flakiness__item_with_no_usable_trial__counted_as_skipped():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = _trials({"a": [1, 1]}) + [
        _trial("b", 1, 0.0, scoring_failed=True),
        _trial("b", 2, float("inf")),
    ]

    scores = _scores_by_name(scorer(results))

    rate = scores["equals_metric_flaky_item_rate"]
    assert rate.metadata["items"] == 1
    assert rate.metadata["skipped_items"] == 1


def test_flakiness__list_metric_with_one_trial__not_counted_as_several_trials():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = [_trial_with_scores("a", 1, _scores(1.0, 0.0))]

    scores = scorer(results)

    assert [score.scoring_failed for score in scores] == [True, True]


def test_flakiness__list_metric__each_trial_contributes_the_mean_of_its_scores():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = [
        _trial_with_scores("a", 1, _scores(1.0, 0.0)),
        _trial_with_scores("a", 2, _scores(1.0, 1.0)),
    ]

    scores = _scores_by_name(scorer(results))

    # Trial means 0.5 and 1.0: both pass at 0.5, so not flaky.
    assert scores["equals_metric_flaky_item_rate"].value == 0.0
    assert scores["equals_metric_trial_std"].value == pytest.approx(
        statistics.stdev([0.5, 1.0])
    )


def test_flakiness__other_metrics__ignored():
    scorer = consistency.flakiness(metric_name="equals_metric")
    results = _trials({"a": [1, 1]}) + [
        _trial("a", 1, 0.0, name="other_metric"),
        _trial("a", 2, 1.0, name="other_metric"),
    ]

    scores = _scores_by_name(scorer(results))

    assert scores["equals_metric_flaky_item_rate"].value == 0.0


def test_flakiness__no_item_with_two_trials__both_scores_failed_and_warned(caplog):
    scorer = consistency.flakiness(metric_name="equals_metric")

    with caplog.at_level(logging.WARNING, logger=consistency.__name__):
        scores = scorer(_trials({"a": [1], "b": [0]}))

    assert [score.scoring_failed for score in scores] == [True, True]
    assert "trial_count of 2 or more" in scores[0].reason
    assert scores[0].reason in caplog.text
    assert all(
        score.metadata
        == {"items": 0, "flaky_items": 0, "skipped_items": 2, "threshold": 0.5}
        for score in scores
    )


def test_flakiness__metric_name_not_found__reason_names_the_scores_found(caplog):
    scorer = consistency.flakiness(metric_name="equals")

    with caplog.at_level(logging.WARNING, logger=consistency.__name__):
        scores = scorer(_trials({"a": [1, 0, 1], "b": [1, 1, 1]}))

    assert [score.scoring_failed for score in scores] == [True, True]
    reason = scores[0].reason
    assert "No score named 'equals' was found" in reason
    assert "'equals_metric'" in reason
    assert "trial_count" not in reason
    assert reason in caplog.text


def test_flakiness__boolean_scores__counted_like_the_run_summary():
    scorer = consistency.flakiness(metric_name="equals_metric")

    scores = _scores_by_name(scorer(_trials({"a": [True, False]})))

    assert scores["equals_metric_flaky_item_rate"].value == 1.0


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


def _pass_rates(scores, k):
    by_name = _scores_by_name(scores)
    return (
        by_name[f"equals_metric_pass_at_{k}"].value,
        by_name[f"equals_metric_pass_hat_{k}"].value,
    )


@pytest.mark.parametrize(
    "values, k, pass_at_k, pass_hat_k",
    [
        ([1, 1, 1], 3, 1.0, 1.0),
        ([0, 0, 0], 3, 0.0, 0.0),
        ([1, 0, 1], 3, 1.0, 0.0),
        # Of the 3 pairs of trials, all have a pass and 1 has two.
        ([1, 0, 1], 2, 1.0, 1 / 3),
        # Of the 6 pairs of trials, 3 have a pass and none has two.
        ([0, 0, 1, 0], 2, 0.5, 0.0),
        ([1, 0, 1, 0], 1, 0.5, 0.5),
    ],
)
def test_pass_rate__one_item__share_of_the_groups_of_k_trials(
    values, k, pass_at_k, pass_hat_k
):
    scorer = consistency.pass_rate(metric_name="equals_metric", k=k)

    rates = _pass_rates(scorer(_trials({"a": values})), k)

    assert rates == (pytest.approx(pass_at_k), pytest.approx(pass_hat_k))


@pytest.mark.parametrize("k", [1, 2, 3, 4, 5])
@pytest.mark.parametrize("passes", [0, 1, 2, 3, 4, 5])
def test_pass_rate__any_k__same_as_listing_every_group_of_trials(passes, k):
    values = [1] * passes + [0] * (5 - passes)
    groups = list(itertools.combinations(values, k))
    scorer = consistency.pass_rate(metric_name="equals_metric", k=k)

    rates = _pass_rates(scorer(_trials({"a": values})), k)

    assert rates == (
        pytest.approx(sum(any(group) for group in groups) / len(groups)),
        pytest.approx(sum(all(group) for group in groups) / len(groups)),
    )


def test_pass_rate__several_items__averaged_with_each_item_counting_once():
    scorer = consistency.pass_rate(metric_name="equals_metric", k=2)

    scores = scorer(_trials({"a": [1, 1, 1, 1], "b": [0, 0], "c": [1, 0]}))

    assert _pass_rates(scores, 2) == (pytest.approx(2 / 3), pytest.approx(1 / 3))
    assert all(
        score.metadata == {"items": 3, "skipped_items": 0, "k": 2, "threshold": 0.5}
        for score in scores
    )


def test_pass_rate__value_equal_to_threshold__counts_as_a_pass():
    scorer = consistency.pass_rate(metric_name="equals_metric", k=2, threshold=0.7)

    scores = scorer(_trials({"a": [0.7, 0.9], "b": [0.69, 0.9]}))

    assert _pass_rates(scores, 2) == (1.0, 0.5)


def test_pass_rate__items_with_fewer_than_k_usable_trials__skipped():
    scorer = consistency.pass_rate(metric_name="equals_metric", k=2)
    results = _trials({"a": [1, 1], "b": [0]}) + [
        _trial("c", 1, 0.0),
        _trial("c", 2, 0.0, scoring_failed=True),
        _trial("c", 3, float("nan")),
    ]

    scores = scorer(results)

    assert _pass_rates(scores, 2) == (1.0, 1.0)
    assert scores[0].metadata["items"] == 1
    assert scores[0].metadata["skipped_items"] == 2


def test_pass_rate__no_item_with_k_trials__both_scores_failed_and_warned(caplog):
    scorer = consistency.pass_rate(metric_name="equals_metric", k=3)

    with caplog.at_level(logging.WARNING, logger=consistency.__name__):
        scores = scorer(_trials({"a": [1, 1], "b": [0, 1]}))

    assert [score.scoring_failed for score in scores] == [True, True]
    assert "trial_count of 3 or more" in scores[0].reason
    assert scores[0].reason in caplog.text
    assert scores[0].metadata["skipped_items"] == 2


def test_pass_rate__metric_name_not_found__reason_names_the_scores_found():
    scorer = consistency.pass_rate(metric_name="equals", k=2)

    scores = scorer(_trials({"a": [1, 1]}))

    assert [score.scoring_failed for score in scores] == [True, True]
    assert "No score named 'equals' was found" in scores[0].reason


@pytest.mark.parametrize(
    "kwargs",
    [
        {"metric_name": "", "k": 2},
        {"metric_name": "equals_metric", "k": 2, "threshold": float("nan")},
        {"metric_name": "equals_metric", "k": 0},
        {"metric_name": "equals_metric", "k": -1},
        {"metric_name": "equals_metric", "k": True},
        {"metric_name": "equals_metric", "k": 2.0},
        {"metric_name": "equals_metric", "k": "2"},
    ],
)
def test_pass_rate__invalid_arguments__raise_value_error(kwargs):
    with pytest.raises(ValueError):
        consistency.pass_rate(**kwargs)
