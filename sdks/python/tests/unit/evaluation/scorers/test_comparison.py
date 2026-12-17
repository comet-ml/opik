import logging

import pytest

from opik.evaluation import test_case, test_result
from opik.evaluation.metrics import score_result
from opik.evaluation.scorers import comparison

DIFFERENCE = "quality_vs_baseline"
P_VALUE = "quality_vs_baseline_p_value"


def _result(item_id, trial_id=1, value=0.0, name="quality", scoring_failed=False):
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


def _results(values):
    """One trial per item, the items being numbered in order."""
    return [_result(f"item-{i}", value=value) for i, value in enumerate(values)]


def _compare(baseline, current):
    scorer = comparison.versus_baseline(metric_name="quality", baseline=baseline)
    return {score.name: score for score in scorer(current)}


# The expected p-values are counted by hand: of the 2**n ways to give the n
# changed items a sign, how many add up to at least as much, up or down.
@pytest.mark.parametrize(
    "baseline, current, difference, p_value",
    [
        pytest.param([0, 0, 0], [1, 1, 1], 1.0, 2 / 8, id="3-of-3-higher"),
        pytest.param([0] * 6, [1] * 6, 1.0, 2 / 64, id="6-of-6-higher"),
        pytest.param([1] * 6, [0] * 6, -1.0, 2 / 64, id="6-of-6-lower"),
        # 4 up and 1 down: (5 + 1) patterns with 4 or more up, doubled.
        pytest.param([0] * 4 + [1], [1] * 4 + [0], 0.6, 12 / 32, id="4-up-1-down"),
        pytest.param([0, 1], [1, 0], 0.0, 1.0, id="1-up-1-down"),
        # Unchanged items shrink the mean but say nothing about the direction.
        pytest.param([0, 0, 0, 1], [1, 1, 1, 1], 0.75, 2 / 8, id="unchanged-item"),
        pytest.param(
            [0] * 3 + [1] * 17, [1] * 20, 3 / 20, 2 / 8, id="many-unchanged-items"
        ),
        pytest.param([1, 0], [1, 0], 0.0, 1.0, id="same-scores"),
        # +0.3 +0.2 -0.1 = 0.4. Only +++ (0.6) and ++- (0.4) reach it, and their
        # mirror images.
        pytest.param([0, 0, 0.1], [0.3, 0.2, 0], 0.4 / 3, 4 / 8, id="sizes-count"),
        # Summed as floats in another order, totals that are equal on paper can land
        # just below the observed one. Which of these two shows it depends on how
        # the Python version sums floats.
        pytest.param(
            [0, 0, 0, 0.1], [0.1, 0.1, 0.1, 0], 0.05, 10 / 16, id="float-rounding"
        ),
        pytest.param(
            [0, 0, 0.4], [0.1, 0.2, 0], -0.1 / 3, 8 / 8, id="float-rounding-3.12"
        ),
    ],
)
def test_versus_baseline__few_changed_items__exact_p_value(
    baseline, current, difference, p_value
):
    scores = _compare(_results(baseline), _results(current))

    assert scores[DIFFERENCE].value == pytest.approx(difference)
    assert scores[P_VALUE].value == p_value


@pytest.mark.parametrize(
    "higher, lower, expected",
    [
        # Two-sided binomial tail for a fair coin, from
        # 2 * sum(comb(n, k) for k in range(higher, n + 1)) / 2**n.
        pytest.param(60, 40, 0.0569, id="60-up-40-down"),
        pytest.param(15, 5, 0.0414, id="15-up-5-down"),
        pytest.param(50, 50, 1.0, id="50-up-50-down"),
    ],
)
def test_versus_baseline__many_changed_items__p_value_close_to_exact(
    higher, lower, expected
):
    baseline = _results([0] * higher + [1] * lower)
    current = _results([1] * higher + [0] * lower)

    p_value = _compare(baseline, current)[P_VALUE].value

    assert p_value == pytest.approx(expected, abs=0.01)
    # The same two runs give the same answer.
    assert p_value == _compare(baseline, current)[P_VALUE].value


def test_versus_baseline__many_items_all_higher__p_value_is_small_but_not_zero():
    p_value = _compare(_results([0] * 200), _results([1] * 200))[P_VALUE].value

    assert 0 < p_value < 0.001


def test_versus_baseline__items_in_another_order__paired_by_dataset_item():
    baseline = _results([0.9, 0.5, 0.1])
    current = list(reversed(_results([1.0, 0.6, 0.2])))

    scores = _compare(baseline, current)

    assert scores[DIFFERENCE].value == pytest.approx(0.1)
    assert scores[DIFFERENCE].metadata["higher_items"] == 3
    assert scores[P_VALUE].value == 2 / 8


def test_versus_baseline__several_trials__one_value_per_item():
    baseline = [_result("a", trial, value) for trial, value in enumerate([0, 0, 1])]
    current = [_result("a", trial, 1) for trial in range(6)]

    scores = _compare(baseline, current)

    # One item, so one difference however many trials it had.
    assert scores[DIFFERENCE].value == pytest.approx(2 / 3)
    assert scores[DIFFERENCE].metadata["items"] == 1
    assert scores[P_VALUE].value == 1.0


def test_versus_baseline__items_without_a_pair__left_out_counted_and_warned(caplog):
    baseline = _results([0, 0, 0]) + [_result("only-in-baseline", value=1)]
    current = [
        _result("item-0", value=1),
        _result("item-1", value=0, scoring_failed=True),
        _result("item-2", value=float("nan")),
        _result("only-in-current", value=1),
    ]

    with caplog.at_level(logging.WARNING, logger=comparison.__name__):
        scores = _compare(baseline, current)

    assert scores[DIFFERENCE].value == 1.0
    assert scores[DIFFERENCE].metadata == {
        "items": 1,
        "higher_items": 1,
        "lower_items": 0,
        "skipped_items": 4,
        "baseline_mean": 0.0,
        "mean": 1.0,
    }
    assert "covers 1 of 5 items" in caplog.text


def test_versus_baseline__rounding_noise__item_counts_as_unchanged():
    scores = _compare(_results([0.1 + 0.2]), _results([0.3]))

    assert scores[DIFFERENCE].value == 0.0
    assert scores[DIFFERENCE].metadata["lower_items"] == 0


@pytest.mark.parametrize(
    "current, expected_reason",
    [
        ([_result("other", value=1)], "usable 'quality' score in"),
        ([_result("item-0", value=1, name="equals_metric")], "found: 'equals_metric'"),
    ],
)
def test_versus_baseline__nothing_to_compare__both_scores_failed_and_warned(
    caplog, current, expected_reason
):
    with caplog.at_level(logging.WARNING, logger=comparison.__name__):
        scores = _compare(_results([1, 0]), current)

    assert set(scores) == {DIFFERENCE, P_VALUE}
    assert all(score.scoring_failed for score in scores.values())
    assert expected_reason in scores[DIFFERENCE].reason
    assert scores[DIFFERENCE].reason in caplog.text


@pytest.mark.parametrize(
    "baseline, message",
    [
        ([], "found: none"),
        ([_result("a", value=1, name="equals_metric")], "found: 'equals_metric'"),
        ([_result("a", scoring_failed=True)], "failed or not finite"),
    ],
)
def test_versus_baseline__unusable_baseline__raises_before_the_run(baseline, message):
    with pytest.raises(ValueError, match=message):
        comparison.versus_baseline(metric_name="quality", baseline=baseline)
