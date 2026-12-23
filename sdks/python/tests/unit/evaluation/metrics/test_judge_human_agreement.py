import numpy as np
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


@pytest.mark.parametrize(
    "judge,humans,value,judge_distance",
    [
        pytest.param(
            ["pass"] * 10,
            [["pass", "pass"]] * 8 + [["fail", "fail"]] * 2,
            0.0,
            0.2,
            id="constant_judge_on_unanimous_binary_items__zero",
        ),
        pytest.param(
            ["fail"] * 3 + ["pass"] * 3,
            [["pass", "pass"]] * 3 + [["fail", "fail"]] * 3,
            -1.0,
            1.0,
            id="judge_contradicts_unanimous_humans__negative",
        ),
        # Pooled labels: 4 p and 8 f. R = 2/3, 1/3, 1/3; C = 1/2, 0, 0;
        # D = 1/4, 0, 0. Weights 1/6, 1/3, 1/3.
        # HCA = (1/6 * 5/12 + 2 * 1/9) / (1/36 + 2 * 1/9) = 11/9.
        pytest.param(
            ["p", "f", "f"],
            [["p", "p", "p", "f"], ["f"] * 4, ["f"] * 4],
            11 / 9,
            1 / 12,
            id="judge_closer_than_humans_to_each_other__above_one",
        ),
    ],
)
def test_score__hand_computed_cases__expected_value(
    judge, humans, value, judge_distance
):
    result = _metric().score(judge_labels=judge, human_labels=humans)
    assert result.value == pytest.approx(value, abs=1e-12)
    assert result.metadata["judge_distance"] == pytest.approx(judge_distance)


def test_score__numpy_arrays__same_result_as_lists():
    judge = ["pass", "fail"] * 3
    humans = [["pass", "pass"], ["fail", "fail"]] * 3
    expected = _metric().score(judge_labels=judge, human_labels=humans).value
    as_arrays = _metric().score(
        judge_labels=np.array(judge), human_labels=np.array(humans)
    )
    as_item_arrays = _metric().score(
        judge_labels=judge, human_labels=[np.array(h) for h in humans]
    )
    assert as_arrays.value == pytest.approx(expected)
    assert as_item_arrays.value == pytest.approx(expected)


@pytest.mark.parametrize(
    ("dtype", "multiplier", "offset"),
    [
        pytest.param(np.uint8, 1, 0, id="unsigned-ordinal-ratings"),
        pytest.param(np.int8, 50, -150, id="narrow-signed-subtraction"),
        pytest.param(np.uint64, 1, 2**60, id="large-integers-keep-unit-gaps"),
    ],
)
def test_score__ordinal_numpy_integers__preserve_distances(dtype, multiplier, offset):
    # The two unsigned examples include the same ordinal distances, translated
    # to different offsets. Directly converting the large labels to float
    # would lose differences of one, so subtract exact integral values first.
    judge = [offset + multiplier * n for n in [4, 1, 3]]
    humans = [
        [offset + multiplier * n for n in labels] for labels in [[4, 5], [1, 1], [2, 4]]
    ]
    metric = JudgeHumanAgreement(scale="ordinal", track=False)
    expected = metric.score(judge_labels=judge, human_labels=humans)

    with np.errstate(over="raise"):
        result = metric.score(
            judge_labels=np.array(judge, dtype=dtype),
            human_labels=np.array(humans, dtype=dtype),
        )

    assert expected.value == pytest.approx(161 / 146)
    assert result.value == pytest.approx(expected.value)
    assert result.metadata["judge_distance"] == pytest.approx(0.5 * multiplier)
    assert result.metadata["human_distance"] == pytest.approx(multiplier)
    assert result.metadata["random_distance"] == pytest.approx(31 / 18 * multiplier)


def test_score__ordinal_mixed_numpy_dtypes__preserve_promotion():
    # Under NumPy 2, float32 minus a Python int can round the int before
    # subtraction, unlike float32 minus a NumPy int64. Only promote pairs
    # of integers so this valid mixed-dtype input keeps its unit distances.
    offset = 2**24
    judge = [offset + n for n in [4, 0, 2]]
    humans = [[offset + n for n in labels] for labels in [[3, 5], [0, 0], [1, 4]]]
    metric = _metric(scale="ordinal")
    expected = metric.score(judge_labels=judge, human_labels=humans)
    result = metric.score(
        judge_labels=np.array(judge, dtype=np.float32),
        human_labels=np.array(humans, dtype=np.int64),
    )
    assert result.value == pytest.approx(expected.value)
    assert result.metadata["judge_distance"] == pytest.approx(
        expected.metadata["judge_distance"]
    )


def test_score__series_items_with_any_index__same_result_as_lists():
    pd = pytest.importorskip("pandas")
    judge = ["pass", "fail"] * 3
    humans = [["pass", "pass"], ["fail", "fail"]] * 3
    expected = _metric().score(judge_labels=judge, human_labels=humans).value
    series = [pd.Series(h, index=["h1", "h2"]) for h in humans]
    result = _metric().score(
        judge_labels=pd.Series(judge, index=range(10, 16)), human_labels=series
    )
    assert result.value == pytest.approx(expected)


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


@pytest.mark.parametrize("min_items,decided", [(12, True), (13, False)])
def test_score__exactly_min_items__replacement_decided(min_items, decided):
    judge, humans = _spread_dataset()
    result = _metric(min_items=min_items).score(judge_labels=judge, human_labels=humans)
    assert (result.metadata["can_replace_a_human"] is not None) is decided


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


def test_score__higher_confidence_level__lower_bound_lower():
    judge, humans = _spread_dataset()
    bounds = [
        _metric(min_items=2, confidence_level=level)
        .score(judge_labels=judge, human_labels=humans)
        .metadata["difference_lower_bound"]
        for level in (0.8, 0.99)
    ]
    assert bounds[1] < bounds[0]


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
        (5, [["a", "a"]], "not strings"),
        ({"i0": "a", "i1": "b"}, [["a", "a"], ["b", "b"]], "not strings"),
        (["a", "b"], [{0: "a", 1: "a"}, ["b", "b"]], "one list of human"),
        (["a", "b"], [["a", ["x"]], ["b", "b"]], "single value"),
        (["a"], [["a", "a"]], "random reference"),
        (["a", "b"], [["a", "a"], ["a", "a"]], "random reference"),
        (["a", "b"], [["a", "b"], ["b", "a"]], "random reference"),
        # Exactly zero weight on every item, though rounding leaves R - C near 1e-16.
        (
            ["a", "a", "c", "c"],
            [["a", "c", "a"], ["b", "a", "a"], ["c", "b", "c"], ["c", "c", "a"]],
            "random reference",
        ),
    ],
)
def test_score__invalid_input__raises_with_reason(judge, humans, message):
    with pytest.raises(MetricComputationError, match=message):
        _metric().score(judge_labels=judge, human_labels=humans)


@pytest.mark.parametrize(
    "judge,humans",
    [
        (["a", "b"], [["a", "a"], ["b", "b"]]),
        ([True, 1], [[1, 1], [2, 2]]),
        (np.array([True, False], dtype=bool), [[1, 1], [2, 2]]),
        ([1, 2], np.array([[True, True], [False, False]], dtype=bool)),
    ],
)
def test_score__ordinal_scale_with_non_numeric_labels__raises(judge, humans):
    with pytest.raises(MetricComputationError, match="numeric labels"):
        _metric(scale="ordinal").score(judge_labels=judge, human_labels=humans)


@pytest.mark.parametrize("bad", [float("nan"), float("inf")])
def test_score__ordinal_scale_with_non_finite_rating__raises(bad):
    with pytest.raises(MetricComputationError, match="finite ratings"):
        _metric(scale="ordinal").score(
            judge_labels=[1, bad, 3], human_labels=[[1, 1], [2, 2], [3, 3]]
        )
