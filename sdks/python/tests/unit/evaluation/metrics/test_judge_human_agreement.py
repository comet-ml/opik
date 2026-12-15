import pytest

from opik.evaluation.metrics import JudgeHumanAgreement
from opik.exceptions import MetricComputationError


def _metric(**kwargs):
    return JudgeHumanAgreement(track=False, **kwargs)


def test_score__hand_computed_example__matches_eq_8():
    # Pooled human labels are 6 pass and 6 fail, so the random scorer's distance
    # to each item's humans is R = 0.5 on every item.
    # Judge distance D: 1/3, 0, 0, 2/3. Human distance C: 2/3, 0, 0, 2/3.
    # Weights max(0, R - C): 0, 0.5, 0.5, 0 (the split items drop out).
    # HCA = (0.5 * 0.5 + 0.5 * 0.5) / (0.5 * 0.5 + 0.5 * 0.5) = 1.0.
    result = _metric().score(
        judge_labels=["pass", "fail", "pass", "pass"],
        human_labels=[
            ["pass", "pass", "fail"],
            ["fail", "fail", "fail"],
            ["pass", "pass", "pass"],
            ["fail", "pass", "fail"],
        ],
    )
    assert result.value == pytest.approx(1.0)
    assert result.metadata["judge_distance"] == pytest.approx(0.25)
    assert result.metadata["human_distance"] == pytest.approx(1 / 3)
    assert result.metadata["random_distance"] == pytest.approx(0.5)
    assert result.metadata["weighted_items"] == 2


def test_score__ordinal_scale__gives_partial_credit_for_near_misses():
    # Pooled human ratings are three 1s and three 3s, so R = 1 on every item.
    # Item 1: D = 0, C = 0, w = 1. Item 2: D = |2 - 3| = 1, C = 0, w = 1.
    # Item 3: C = 2 > R, so w = 0. HCA = (1 * 1 + 1 * 0) / (1 + 1) = 0.5.
    judge = [1, 2, 3]
    humans = [[1, 1], [3, 3], [1, 3]]
    ordinal = _metric(scale="ordinal").score(judge_labels=judge, human_labels=humans)
    assert ordinal.value == pytest.approx(0.5)
    # As nominal labels, 2 is simply wrong: (0.5 * 0.5 - 0.5 * 0.5) / 0.5 = 0.0.
    nominal = _metric().score(judge_labels=judge, human_labels=humans)
    assert nominal.value == pytest.approx(0.0, abs=1e-12)


def test_score__unequal_panel_sizes__uses_per_item_random_reference():
    # Pooled labels: 9 a and 5 b. The random scorer's distance to each item's
    # humans is 5/14, 9/14, 9/14 and 1/2, averaging 0.5357. A pooled chance term
    # that counts every human label would give 1 - (81 + 25) / 196 = 0.4592.
    # Eq. 8 with exact fractions gives 61/187.
    result = _metric().score(
        judge_labels=["a", "b", "a", "a"],
        human_labels=[["a"] * 8, ["b", "b"], ["b", "b"], ["a", "b"]],
    )
    assert result.metadata["random_distance"] == pytest.approx(15 / 28)
    assert result.value == pytest.approx(61 / 187)


def test_score__constant_judge_on_unanimous_binary_items__scores_zero():
    humans = [["pass", "pass"]] * 8 + [["fail", "fail"]] * 2
    result = _metric().score(judge_labels=["pass"] * 10, human_labels=humans)
    assert result.value == pytest.approx(0.0, abs=1e-12)
    assert result.metadata["judge_distance"] == pytest.approx(0.2)


def test_score__judge_contradicts_unanimous_humans__negative_score():
    humans = [["pass", "pass"]] * 3 + [["fail", "fail"]] * 3
    judge = ["fail"] * 3 + ["pass"] * 3
    result = _metric().score(judge_labels=judge, human_labels=humans)
    assert result.value == pytest.approx(-1.0)


def test_score__judge_matches_unanimous_humans__can_replace_one():
    humans = [["pass", "pass", "pass"]] * 60 + [["fail", "fail", "fail"]] * 60
    judge = ["pass"] * 60 + ["fail"] * 60
    result = _metric().score(judge_labels=judge, human_labels=humans)
    assert result.value == pytest.approx(1.0)
    assert result.metadata["difference_lower_bound"] == pytest.approx(0.0)
    assert result.metadata["can_replace_a_human"] is True


def test_score__fewer_items_than_min_items__no_replacement_decision():
    result = _metric().score(
        judge_labels=["a", "b"],
        human_labels=[["a", "a", "a"], ["b", "b", "b"]],
    )
    assert result.metadata["can_replace_a_human"] is None
    assert result.metadata["difference_lower_bound"] is None
    assert result.metadata["n_items"] == 2


def _spread_dataset():
    humans = [["p", "p", "p"]] * 6 + [["f", "f", "f"]] * 4 + [["p", "p", "f"]] * 2
    judge = ["p"] * 5 + ["f"] + ["f"] * 4 + ["p", "f"]
    return judge, humans


@pytest.mark.parametrize("offset,expected", [(-0.01, False), (0.01, True)])
def test_score__margin_either_side_of_lower_bound__decides_replacement(
    offset, expected
):
    judge, humans = _spread_dataset()
    bound = (
        _metric(min_items=2, margin=0.0)
        .score(judge_labels=judge, human_labels=humans)
        .metadata["difference_lower_bound"]
    )
    assert bound < 0.0
    result = _metric(min_items=2, margin=-bound + offset).score(
        judge_labels=judge, human_labels=humans
    )
    assert result.metadata["can_replace_a_human"] is expected


def test_score__higher_confidence_level__lower_bound_not_higher():
    judge, humans = _spread_dataset()
    bounds = [
        _metric(min_items=2, confidence_level=level)
        .score(judge_labels=judge, human_labels=humans)
        .metadata["difference_lower_bound"]
        for level in (0.8, 0.99)
    ]
    assert bounds[1] <= bounds[0]


def test_score__same_labels__same_result():
    judge, humans = _spread_dataset()
    first = _metric(min_items=2).score(judge_labels=judge, human_labels=humans)
    second = _metric(min_items=2).score(judge_labels=judge, human_labels=humans)
    assert first.value == second.value
    assert first.metadata == second.metadata


@pytest.mark.parametrize(
    "kwargs,message",
    [
        ({"scale": "interval"}, "scale"),
        ({"confidence_level": 0.0}, "confidence_level"),
        ({"confidence_level": 1.0}, "confidence_level"),
        ({"margin": -0.1}, "margin"),
        ({"n_resamples": 0}, "n_resamples"),
        ({"min_items": 1}, "min_items"),
    ],
)
def test_init__invalid_argument__raises_value_error(kwargs, message):
    with pytest.raises(ValueError, match=message):
        _metric(**kwargs)


@pytest.mark.parametrize(
    "judge,humans,message",
    [
        (None, [["a", "a"]], "both required"),
        (["a"], None, "both required"),
        (["a", "b"], [["a", "a"], None], "at least two human labels"),
        (["a"], [["a", "a"], ["b", "b"]], "one entry per item"),
        ([], [], "At least one item"),
        (["a"], [["a"]], "at least two human labels"),
        (["pass", "pass", "fail"], ["pass", "pass", "fail"], "one list of human"),
        (["a", "b"], [1, 2], "one list of human"),
        ("ab", [["a", "a"], ["b", "b"]], "not strings"),
        (["a"], [["a", "a"]], "random reference"),
        (["a", "b"], [["a", "a"], ["a", "a"]], "random reference"),
        (["a", "b"], [["a", "b"], ["b", "a"]], "random reference"),
    ],
)
def test_score__invalid_input__raises_with_reason(judge, humans, message):
    with pytest.raises(MetricComputationError, match=message):
        _metric().score(judge_labels=judge, human_labels=humans)


@pytest.mark.parametrize(
    "judge,humans",
    [(["a", "b"], [["a", "a"], ["b", "b"]]), ([True, 1], [[1, 1], [2, 2]])],
)
def test_score__ordinal_scale_with_non_numeric_labels__raises(judge, humans):
    with pytest.raises(MetricComputationError, match="numeric labels"):
        _metric(scale="ordinal").score(judge_labels=judge, human_labels=humans)
