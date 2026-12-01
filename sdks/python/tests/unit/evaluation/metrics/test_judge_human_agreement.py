import pytest

from opik.evaluation.metrics import JudgeHumanAgreement
from opik.exceptions import MetricComputationError


def _metric(**kwargs):
    return JudgeHumanAgreement(track=False, **kwargs)


def test_hand_computed_example():
    # Judge vs each human: 2/3, 1, 1, 1/3 -> J = 0.75.
    # Human vs human (ordered pairs): 1/3, 1, 1, 1/3 -> H = 2/3.
    # Pooled human labels are 6 pass and 6 fail -> chance C = 0.5.
    # Human-ceiling agreement = (0.75 - 0.5) / (2/3 - 0.5) = 1.5.
    result = _metric().score(
        judge_labels=["pass", "fail", "pass", "pass"],
        human_labels=[
            ["pass", "pass", "fail"],
            ["fail", "fail", "fail"],
            ["pass", "pass", "pass"],
            ["fail", "pass", "fail"],
        ],
    )
    assert result.metadata["judge_agreement"] == pytest.approx(0.75)
    assert result.metadata["human_agreement"] == pytest.approx(2 / 3)
    assert result.metadata["chance_agreement"] == pytest.approx(0.5)
    assert result.value == pytest.approx(1.5)


def test_always_pass_judge_falls_well_short_of_the_human_ceiling():
    # Humans agree on every item (8 pass, 2 fail); a judge that always says pass
    # matches them 80% of the time, which is far from the ceiling once chance
    # (0.8^2 + 0.2^2 = 0.68) is taken out: (0.8 - 0.68) / (1 - 0.68) = 0.375.
    humans = [["pass", "pass"]] * 8 + [["fail", "fail"]] * 2
    result = _metric().score(judge_labels=["pass"] * 10, human_labels=humans)
    assert result.metadata["judge_agreement"] == pytest.approx(0.8)
    assert result.value == pytest.approx(0.375)
    assert result.metadata["difference"] == pytest.approx(-0.2)
    assert result.metadata["can_replace_a_human"] is False


def test_judge_that_matches_unanimous_humans_can_replace_one():
    humans = [["pass", "pass", "pass"]] * 6 + [["fail", "fail", "fail"]] * 6
    judge = ["pass"] * 6 + ["fail"] * 6
    result = _metric().score(judge_labels=judge, human_labels=humans)
    assert result.value == pytest.approx(1.0)
    assert result.metadata["difference_lower_bound"] == pytest.approx(0.0)
    assert result.metadata["can_replace_a_human"] is True


def test_result_is_reproducible():
    humans = [["a", "b"], ["a", "a"], ["b", "b"], ["b", "a"], ["a", "a"]]
    judge = ["a", "a", "b", "a", "b"]
    first = _metric().score(judge_labels=judge, human_labels=humans)
    second = _metric().score(judge_labels=judge, human_labels=humans)
    assert first.metadata == second.metadata


@pytest.mark.parametrize(
    "judge,humans",
    [
        ([], []),
        (["a"], [["a", "a"], ["b", "b"]]),
        (["a"], [["a"]]),
        (["a", "b"], [["a", "b"], ["b", "a"]]),
        (None, [["a", "a"]]),
        (["a"], None),
        (["a", "b"], [["a", "a"], None]),
    ],
)
def test_invalid_inputs_raise(judge, humans):
    with pytest.raises(MetricComputationError):
        _metric().score(judge_labels=judge, human_labels=humans)
