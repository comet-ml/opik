"""#8134 defect 1: an aggregate that drops failed scores must say how many it dropped.

``calculate_aggregated_statistics`` has never counted a metric's failed scores, so
``result.scores["m"].mean`` over 5 survivors was indistinguishable from a mean over
10 scores. These tests pin the fix: ``failed_count`` on the aggregate, the count in
the console statistics table, and one fixed WARNING per session for the case that
has no mean to attach the count to (a metric whose every score failed).

The survivor statistics themselves are deliberately unchanged: a failed score is
not averaged in at the ``0.0`` the engine records for it, because that would make a
crashed metric read as one that deliberately scored zero.
"""

import io
import logging
import math
import re
import statistics
from typing import List
from unittest import mock

import numpy as np
import pytest
from opik import _logging
from opik.evaluation import (
    evaluation_result,
    report,
    score_statistics,
    test_case,
    test_result,
)
from opik.evaluation.engine import helpers as engine_helpers
from opik.evaluation.metrics import score_result


def _score(
    name: str, value: float, scoring_failed: bool = False
) -> score_result.ScoreResult:
    if scoring_failed:
        return score_result.ScoreResult(
            name=name, value=value, reason="boom", scoring_failed=True
        )
    return score_result.ScoreResult(name=name, value=value)


def _result(
    dataset_item_id: str, trial_id: int, scores: List[score_result.ScoreResult]
) -> test_result.TestResult:
    return test_result.TestResult(
        test_case=test_case.TestCase(
            trace_id=f"trace-{dataset_item_id}-{trial_id}",
            dataset_item_id=dataset_item_id,
            mapped_scoring_inputs={"input": "x"},
            task_output={"output": "y"},
        ),
        score_results=scores,
        trial_id=trial_id,
    )


def _five_ok_five_failed() -> List[test_result.TestResult]:
    results = [
        _result(f"item-{i}", 1, [_score("hallucination", 1.0)]) for i in range(5)
    ]
    results += [
        _result(f"item-{i}", 1, [_score("hallucination", 0.0, scoring_failed=True)])
        for i in range(5, 10)
    ]
    return results


@pytest.fixture
def logger(monkeypatch: pytest.MonkeyPatch) -> mock.Mock:
    # Opik's logging setup disables propagation for the "opik" logger, so caplog
    # sees nothing; the module logger is asserted on directly. raising=False so
    # the assertion fails on code that has no logger at all, rather than erroring.
    spy = mock.Mock()
    monkeypatch.setattr(score_statistics, "LOGGER", spy, raising=False)
    monkeypatch.setattr(_logging, "LOG_ONCE_CACHE", set())
    return spy


def test_partial_failures_keep_the_survivor_mean_and_report_the_count(
    logger: mock.Mock,
):
    statistics_by_name = score_statistics.calculate_aggregated_statistics(
        _five_ok_five_failed()
    )

    stats = statistics_by_name["hallucination"]
    assert stats.mean == pytest.approx(1.0)
    assert stats.values == [1.0] * 5
    assert stats.failed_count == 5

    assert logger.log.call_count == 1
    level, message = logger.log.call_args[0]
    assert level == logging.WARNING
    assert message == score_statistics.FAILED_SCORES_MESSAGE


def test_the_reported_counts_add_up_to_the_score_records_the_metric_produced():
    results = [
        _result("item-0", 1, [_score("a", 1.0), _score("b", 0.0, scoring_failed=True)]),
        _result("item-1", 1, [_score("a", 0.0, scoring_failed=True), _score("b", 1.0)]),
        _result(
            "item-2",
            1,
            [
                _score("a", 0.0, scoring_failed=True),
                _score("b", 0.0, scoring_failed=True),
            ],
        ),
    ]

    statistics_by_name = score_statistics.calculate_aggregated_statistics(results)

    attempted = {"a": 3, "b": 3}
    for name, stats in statistics_by_name.items():
        assert len(stats.values) + stats.failed_count == attempted[name]
    assert statistics_by_name["a"].mean == pytest.approx(1.0)
    assert statistics_by_name["b"].mean == pytest.approx(1.0)


def test_one_trial_can_produce_several_records_under_one_name():
    """``failed_count`` counts records, not trials, and this says which one it is.

    ``metrics_evaluator._compute_metric_scores`` extends its list with everything a
    metric returns, so one trial can contribute several scores under one name. The
    denominator therefore has to be read as records: collapsing it to trials would
    change which values the mean is taken over, which is not what this counts.
    """
    one_trial = _result(
        "item-0",
        1,
        [
            _score("multi", 1.0),
            _score("multi", 0.0),
            _score("multi", 0.0, scoring_failed=True),
        ],
    )

    stats = score_statistics.calculate_aggregated_statistics([one_trial])["multi"]

    assert stats.values == [1.0, 0.0]
    assert stats.mean == pytest.approx(0.5)
    assert stats.failed_count == 1
    # 3 records came out of 1 trial, so the sum is not a trial count.
    assert len(stats.values) + stats.failed_count == 3


def test_a_metric_that_failed_on_every_trial_is_named_in_a_warning(logger: mock.Mock):
    results = [
        _result(f"item-{i}", 1, [_score("judge", 0.0, scoring_failed=True)])
        for i in range(4)
    ]

    statistics_by_name = score_statistics.calculate_aggregated_statistics(results)

    assert "judge" not in statistics_by_name  # no denominator to average over
    assert logger.log.call_count == 1
    level, message = logger.log.call_args[0]
    assert level == logging.WARNING
    assert message == score_statistics.FAILED_SCORES_MESSAGE


def test_no_failures_changes_no_survivor_statistic_and_logs_nothing(logger: mock.Mock):
    results = [
        _result(f"item-{i}", i + 1, [_score("accuracy", v)])
        for i, v in enumerate([0.7, 0.8, 0.9])
    ]

    statistics_by_name = score_statistics.calculate_aggregated_statistics(results)

    stats = statistics_by_name["accuracy"]
    assert stats.mean == pytest.approx(0.8)
    assert stats.max == 0.9
    assert stats.min == 0.7
    assert stats.values == [0.7, 0.8, 0.9]
    assert stats.std == pytest.approx(0.1, rel=1e-6)
    assert stats.failed_count == 0
    assert logger.log.call_count == 0


def test_a_non_finite_value_on_a_successful_score_is_still_excluded_and_is_not_a_failure(
    logger: mock.Mock,
):
    results = [
        _result("item-0", 1, [_score("weird", float("inf"))]),
        _result("item-1", 2, [_score("weird", float("nan"))]),
        _result("item-2", 3, [_score("weird", 2.0)]),
    ]

    statistics_by_name = score_statistics.calculate_aggregated_statistics(results)

    stats = statistics_by_name["weird"]
    assert stats.values == [2.0]
    assert stats.mean == pytest.approx(2.0)
    assert stats.failed_count == 0
    assert logger.log.call_count == 0


def test_the_count_reaches_the_aggregate_view_a_caller_reads():
    eval_result = evaluation_result.EvaluationResult(
        experiment_id="exp1",
        dataset_id="dataset1",
        experiment_name="experiment",
        test_results=_five_ok_five_failed(),
        experiment_url="http://test.comet.com",
        trial_count=10,
    )

    view = eval_result.aggregate_evaluation_scores()

    assert view.aggregated_scores["hallucination"].failed_count == 5
    assert view.aggregated_scores["hallucination"].mean == pytest.approx(1.0)


def test_the_per_dataset_item_view_reports_its_own_counts_per_item():
    results = [
        _result("item-1", 1, [_score("m", 1.0)]),
        _result("item-1", 2, [_score("m", 0.0, scoring_failed=True)]),
        _result("item-2", 1, [_score("m", 0.0, scoring_failed=True)]),
        _result("item-2", 2, [_score("m", 0.0, scoring_failed=True)]),
    ]
    eval_result = evaluation_result.EvaluationResult(
        experiment_id="exp1",
        dataset_id="dataset1",
        experiment_name="experiment",
        test_results=results,
        experiment_url="http://test.comet.com",
        trial_count=4,
    )

    item_results = eval_result.group_by_dataset_item_view().dataset_items

    assert item_results["item-1"].scores["m"].mean == pytest.approx(1.0)
    assert item_results["item-1"].scores["m"].failed_count == 1
    assert "m" not in item_results["item-2"].scores


def test_failed_count_defaults_to_zero_so_existing_construction_still_works():
    positional = score_statistics.ScoreStatistics(1.0, 1.0, 1.0, [1.0], None)
    keyword = score_statistics.ScoreStatistics(mean=1.0, max=1.0, min=1.0, values=[1.0])

    assert positional.failed_count == 0
    assert keyword == positional


def test_the_warning_is_fixed_and_fires_once_per_session(logger: mock.Mock):
    """The message carries no metric name or item id, so log-once can deduplicate it."""
    for _ in range(3):
        score_statistics.calculate_aggregated_statistics(_five_ok_five_failed())

    assert logger.log.call_args.args == (
        logging.WARNING,
        score_statistics.FAILED_SCORES_MESSAGE,
    )
    assert [call.args[0] for call in logger.debug.call_args_list] == [
        score_statistics.FAILED_SCORES_MESSAGE,
        score_statistics.FAILED_SCORES_MESSAGE,
    ]
    assert "hallucination" not in score_statistics.FAILED_SCORES_MESSAGE


def test_the_console_table_shows_the_failed_count(monkeypatch: pytest.MonkeyPatch):
    eval_result = evaluation_result.EvaluationResult(
        experiment_id="exp1",
        dataset_id="dataset1",
        experiment_name="experiment",
        test_results=_five_ok_five_failed(),
        experiment_url="http://test.comet.com",
        trial_count=10,
    )
    output = io.StringIO()
    console = report.console.Console(file=output, width=200)
    monkeypatch.setattr(report.console, "Console", lambda: console)

    report.display_evaluation_scores_statistics("dataset", eval_result)

    rendered = output.getvalue()
    assert "Failed" in rendered
    row = next(line for line in rendered.splitlines() if "hallucination" in line)
    cells = [cell.strip() for cell in re.split(r"[│┃]", row) if cell.strip()]
    assert cells[0] == "hallucination"
    assert cells[-1] == "5"


@pytest.mark.parametrize(
    "value",
    [np.float32(0.25), np.int64(1)],
    ids=["np-float32", "np-int64"],
)
def test_numpy_scores_are_part_of_the_statistics(value):
    results = [
        _result("item-0", 1, [_score("m", 0.5)]),
        _result("item-1", 1, [_score("m", value)]),
    ]

    stats = score_statistics.calculate_aggregated_statistics(results)["m"]

    assert stats.values == [0.5, float(value)]
    assert stats.mean == (0.5 + float(value)) / 2


def test_a_nan_score_is_failed_in_every_view(monkeypatch: pytest.MonkeyPatch):
    # The engine marks the NaN as failed, so the console average, the
    # statistics and the failed counts all agree.
    scores = engine_helpers.mark_invalid_score_values_as_failed(
        [_score("m", 1.0), _score("m", 0.5), _score("m", float("nan"))]
    )
    results = [_result(f"item-{i}", 1, [score]) for i, score in enumerate(scores)]

    average_scores, failed_scores = report._compute_average_scores(results)
    stats = score_statistics.calculate_aggregated_statistics(results)["m"]

    assert average_scores == {"m": "0.7500"}
    assert failed_scores == {"m": 1}
    assert (stats.mean, stats.failed_count) == (0.75, 1)


def test_a_metric_whose_every_score_is_nan_has_no_average_in_any_view(
    logger: mock.Mock,
):
    # With nothing left to average, the console shows no average next to the
    # failed count, and the statistics leave the metric out and warn once.
    scores = engine_helpers.mark_invalid_score_values_as_failed(
        [_score("m", float("nan")) for _ in range(3)]
    )
    results = [_result(f"item-{i}", 1, [score]) for i, score in enumerate(scores)]

    average_scores, failed_scores = report._compute_average_scores(results)
    statistics_by_name = score_statistics.calculate_aggregated_statistics(results)

    assert average_scores == {"m": "None"}
    assert failed_scores == {"m": 3}
    assert "m" not in statistics_by_name
    assert logger.log.call_count == 1
    level, message = logger.log.call_args[0]
    assert level == logging.WARNING
    assert message == score_statistics.FAILED_SCORES_MESSAGE


def _trials(values_by_item) -> List[test_result.TestResult]:
    return [
        _result(item_id, trial_id, [_score("accuracy", value)])
        for item_id, values in values_by_item.items()
        for trial_id, value in enumerate(values)
    ]


def test_calculate_aggregated_statistics__several_trials_per_item__ci_counts_items_not_trials():
    # Three items, three trials each. Trials of one item agree with each other,
    # so the 9 scores carry about as much information as 3 item means.
    results = _trials({"a": [1, 1, 1], "b": [0, 0, 0], "c": [1, 1, 0]})

    stats = score_statistics.calculate_aggregated_statistics(results)["accuracy"]

    # The t interval over the item means 1, 0 and 2/3, with 2 degrees of freedom.
    item_means = [1.0, 0.0, 2 / 3]
    mean = sum(item_means) / 3
    sd = np.std(item_means, ddof=1)
    half_width = 4.3027 * sd / np.sqrt(3)
    assert stats.mean == pytest.approx(mean)
    assert stats.ci_low == pytest.approx(mean - half_width)
    assert stats.ci_high == pytest.approx(mean + half_width)
    # Treating the 9 scores as independent would claim a much narrower interval.
    naive_half_width = 2.3060 * stats.std / np.sqrt(9)
    assert stats.ci_high - stats.ci_low > 2 * naive_half_width


def test_calculate_aggregated_statistics__one_trial_per_item__ci_is_usual_t_interval():
    values = [0.2, 0.9, 0.4, 0.7, 0.5]
    results = _trials({f"item-{i}": [value] for i, value in enumerate(values)})

    stats = score_statistics.calculate_aggregated_statistics(results)["accuracy"]

    half_width = 2.7764 * np.std(values, ddof=1) / np.sqrt(5)
    assert stats.ci_low == pytest.approx(np.mean(values) - half_width)
    assert stats.ci_high == pytest.approx(np.mean(values) + half_width)


def test_calculate_aggregated_statistics__unequal_trials__ci_centered_on_reported_mean():
    # A failed trial leaves item "b" with fewer scores; the interval stays
    # centered on the pooled mean that is reported.
    results = _trials({"a": [1, 1, 0], "b": [0], "c": [1, 0, 1], "d": [1, 1, 1]})

    stats = score_statistics.calculate_aggregated_statistics(results)["accuracy"]

    assert stats.ci_low is not None and stats.ci_high is not None
    assert (stats.ci_low + stats.ci_high) / 2 == pytest.approx(stats.mean)

    # Width: cluster-robust standard error of the pooled mean, with a k / (k - 1)
    # correction and t on k - 1 = 3 degrees of freedom:
    # SE^2 = k / (k - 1) * sum_i (sum_j (y_ij - mean))^2 / N^2
    items = [[1, 1, 0], [0], [1, 0, 1], [1, 1, 1]]
    k, n = len(items), sum(len(values) for values in items)
    mean = sum(sum(values) for values in items) / n
    residual_sums = [sum(value - mean for value in values) for values in items]
    standard_error = math.sqrt(k / (k - 1) * sum(r * r for r in residual_sums)) / n
    assert stats.mean == pytest.approx(0.7)
    assert stats.ci_low == pytest.approx(mean - 3.1824 * standard_error, abs=1e-4)
    assert stats.ci_high == pytest.approx(mean + 3.1824 * standard_error, abs=1e-4)
    # With unequal trials this is not the t interval over the item means,
    # whose center would be (2/3 + 0 + 2/3 + 1) / 4 = 0.583.
    item_means_center = sum(sum(values) / len(values) for values in items) / k
    assert item_means_center == pytest.approx(7 / 12)
    assert abs(item_means_center - stats.mean) > 0.1


def test_item_clustered_ci__scores_near_float_max__no_overflow_and_scales_exactly():
    # Summing two of these overflows a float. The interval of the same scores
    # at an ordinary size, scaled by a power of two, is the exact answer.
    small = {"a": [1.0, 1.0], "b": [1.0, 0.5], "c": [0.25, 1.0]}
    scale = 2.0**1023
    large = {
        item: [value * scale for value in values] for item, values in small.items()
    }

    small_stats = score_statistics.calculate_aggregated_statistics(_trials(small))
    large_stats = score_statistics.calculate_aggregated_statistics(_trials(large))

    assert large_stats["accuracy"].ci_low == small_stats["accuracy"].ci_low * scale
    assert large_stats["accuracy"].ci_high == small_stats["accuracy"].ci_high * scale
    assert math.isfinite(large_stats["accuracy"].ci_low)
    assert math.isfinite(large_stats["accuracy"].ci_high)


def test_item_clustered_ci__item_totals_overflow__finite_interval():
    # Each item's total, 2e308 and 1.9e308, overflows a float.
    ci_low, ci_high = score_statistics.item_clustered_ci(
        [[1e308, 1e308], [1e308, 9e307]]
    )

    assert math.isfinite(ci_low) and math.isfinite(ci_high)
    assert ci_low / 2 + ci_high / 2 == pytest.approx(9.75e307)


@pytest.mark.parametrize(
    "values",
    [
        pytest.param([[1.0, 1.0, 1.0]] * 5, id="every-trial-equal"),
        pytest.param(
            [[1.0, 0.0], [0.0, 1.0], [1.0, 0.0]], id="trials-vary-item-means-equal"
        ),
        pytest.param([[0.5], [0.0, 1.0], [1.0, 0.0, 0.5]], id="different-trial-counts"),
    ],
)
def test_item_clustered_ci__every_item_has_the_same_mean__no_interval(values):
    # Agreement between a few items is not evidence of no uncertainty: with 5
    # items that each pass with probability 0.9, all 5 pass 59% of the time,
    # and a zero-width interval would then claim certainty about 1.0.
    assert score_statistics.item_clustered_ci(values) is None


def test_item_clustered_ci__cancellation_leaves_small_mean__small_terms_kept():
    values = [[1e308, -1e308, 1e-20], [0.0]]

    ci_low, ci_high = score_statistics.item_clustered_ci(values)

    # Exact: mean 2.5e-21, item deviations +-6.25e-22, standard error
    # sqrt(2) * 8.8388e-22 = 1.25e-21, t(1) = 12.7062, half-width 1.5883e-20.
    assert (ci_low + ci_high) / 2 == pytest.approx(
        statistics.mean([1e308, -1e308, 1e-20, 0.0])
    )
    assert ci_low == pytest.approx(2.5e-21 - 12.7062 * 1.25e-21)
    assert ci_high == pytest.approx(2.5e-21 + 12.7062 * 1.25e-21)


def test_item_clustered_ci__true_bounds_beyond_float_range__infinite_bounds():
    # Mean 6.67e307 and standard error 4.44e307 on 1 degree of freedom: the
    # half-width 12.7062 * 4.44e307 = 5.6e308 exceeds the largest float.
    assert score_statistics.item_clustered_ci([[1e308, 1e308], [1.0]]) == (
        -math.inf,
        math.inf,
    )


@pytest.mark.parametrize(
    "values",
    [
        [[math.inf], [1.0]],
        [[1.0, math.nan], [0.5]],
        [[math.nan], [1.0]],
        [[0.5], [1.0, -math.inf]],
    ],
)
def test_item_clustered_ci__non_finite_value_anywhere__no_interval(values):
    assert score_statistics.item_clustered_ci(values) is None


def test_calculate_aggregated_statistics__one_item__no_ci():
    results = _trials({"a": [1, 0, 1]})

    stats = score_statistics.calculate_aggregated_statistics(results)["accuracy"]

    assert stats.ci_low is None
    assert stats.ci_high is None


@pytest.mark.parametrize(
    "degrees_of_freedom, expected",
    # scipy.stats.t.ppf(0.975, df)
    [
        (1, 12.7062),
        (5, 2.5706),
        (30, 2.0423),
        (31, 2.0395),
        (60, 2.0003),
        (1000, 1.9623),
    ],
)
def test_t_quantile_975__known_degrees_of_freedom__matches_scipy(
    degrees_of_freedom, expected
):
    assert score_statistics.t_quantile_975(degrees_of_freedom) == pytest.approx(
        expected, abs=1e-4
    )


@pytest.mark.parametrize("degrees_of_freedom", [0, -1])
def test_t_quantile_975__degrees_of_freedom_below_one__raises_value_error(
    degrees_of_freedom,
):
    with pytest.raises(ValueError, match="at least 1"):
        score_statistics.t_quantile_975(degrees_of_freedom)


def test_display_evaluation_scores_statistics__ci_present__table_shows_ci(
    monkeypatch: pytest.MonkeyPatch,
):
    eval_result = evaluation_result.EvaluationResult(
        experiment_id="exp1",
        dataset_id="dataset1",
        experiment_name="experiment",
        test_results=_trials({"a": [1, 1], "b": [0, 0], "c": [1, 0]}),
        experiment_url="http://test.comet.com",
        trial_count=2,
    )
    output = io.StringIO()
    console = report.console.Console(file=output, width=200)
    monkeypatch.setattr(report.console, "Console", lambda: console)

    report.display_evaluation_scores_statistics("dataset", eval_result)

    rendered = output.getvalue()
    assert "95% CI" in rendered
    stats = eval_result.aggregate_evaluation_scores().aggregated_scores["accuracy"]
    assert f"[{stats.ci_low:.4f}, {stats.ci_high:.4f}]" in rendered


def test_calculate_aggregated_statistics__incomplete_failed_count__flags_statistics_and_warns_once(
    logger: mock.Mock,
):
    results = [_result("item-0", 1, [_score("m", 0.75)])]

    for _ in range(2):
        statistics_by_name = score_statistics.calculate_aggregated_statistics(
            results, failed_count_incomplete=True
        )

    stats = statistics_by_name["m"]
    assert stats.mean == pytest.approx(0.75)
    assert stats.failed_count == 0
    assert stats.failed_count_incomplete is True
    assert logger.log.call_args.args == (
        logging.WARNING,
        score_statistics.INCOMPLETE_FAILED_COUNTS_MESSAGE,
    )


def test_display_evaluation_scores_statistics__incomplete_failed_count__renders_incomplete_marker(
    monkeypatch: pytest.MonkeyPatch,
):
    eval_result = evaluation_result.EvaluationResult(
        experiment_id="exp1",
        dataset_id="dataset1",
        experiment_name="experiment",
        test_results=[_result("item-0", 1, [_score("hallucination", 0.75)])],
        experiment_url="http://test.comet.com",
        trial_count=2,
        failed_count_incomplete=True,
    )
    output = io.StringIO()
    console = report.console.Console(file=output, width=200)
    monkeypatch.setattr(report.console, "Console", lambda: console)

    report.display_evaluation_scores_statistics("dataset", eval_result)

    rendered = output.getvalue()
    row = next(line for line in rendered.splitlines() if "hallucination" in line)
    cells = [cell.strip() for cell in re.split(r"[│┃]", row) if cell.strip()]
    assert cells[0] == "hallucination"
    assert cells[-1] == "0 (incomplete)"
