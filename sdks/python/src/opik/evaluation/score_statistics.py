import dataclasses
import fractions
import logging
import math
import numbers
import statistics
from collections import defaultdict
from typing import Any, Dict, Iterable, List, Optional, Tuple

from opik import _logging
from opik.evaluation import test_result

LOGGER = logging.getLogger(__name__)

FAILED_SCORES_MESSAGE = (
    "Some scores were excluded from aggregated statistics because their metric "
    "failed; see `ScoreStatistics.failed_count`."
)
INCOMPLETE_FAILED_COUNTS_MESSAGE = (
    "Returned `failed_count` values may be incomplete because this resumed "
    "evaluation includes prior completed items whose scoring failures were "
    "not persisted; see `ScoreStatistics.failed_count_incomplete`."
)


@dataclasses.dataclass
class ScoreStatistics:
    """Statistics for a single score metric across multiple trials."""

    mean: float
    max: float
    min: float
    values: List[float]
    std: Optional[float] = None  # Standard deviation (None if count < 2)
    # Scores left out of the statistics because their metric reported
    # ``scoring_failed``. ``len(values) + failed_count`` is the number of score
    # *records* this metric produced, which is more than the number of trials
    # whenever a trial's ``score()`` returned a list: ``metrics_evaluator`` adds
    # every element of such a result, so a metric may contribute several records
    # under one name to a single trial.
    failed_count: int = 0
    # True when computed over a resumed evaluation containing reconstructed
    # prior trials. The backend does not persist failed score records, so
    # ``failed_count`` reflects only failures observed after resume.
    failed_count_incomplete: bool = False
    # 95% confidence interval for ``mean``, clustered by dataset item (None if
    # fewer than 2 items have a score, or if every item has the same mean).
    # Trials of one item share that item's difficulty, so they are not
    # independent observations: the interval treats each item, not each score,
    # as one draw from the dataset.
    ci_low: Optional[float] = None
    ci_high: Optional[float] = None


# Two-sided 95% quantiles of Student's t for 1..30 degrees of freedom.
_T_975 = (
    12.7062, 4.3027, 3.1824, 2.7764, 2.5706, 2.4469, 2.3646, 2.3060, 2.2622, 2.2281,
    2.2010, 2.1788, 2.1604, 2.1448, 2.1314, 2.1199, 2.1098, 2.1009, 2.0930, 2.0860,
    2.0796, 2.0739, 2.0687, 2.0639, 2.0595, 2.0555, 2.0518, 2.0484, 2.0452, 2.0423,
)  # fmt: skip
_Z_975 = 1.959963984540054


def t_quantile_975(degrees_of_freedom: int) -> float:
    """Two-sided 95% quantile of Student's t, without scipy.

    Exact to 4 decimals up to 30 degrees of freedom; beyond that the
    Cornish-Fisher expansion, within 0.005% of the exact value.

    Raises:
        ValueError: if ``degrees_of_freedom`` is less than 1.
    """
    if degrees_of_freedom < 1:
        raise ValueError(
            f"degrees_of_freedom must be at least 1, got {degrees_of_freedom}"
        )
    if degrees_of_freedom <= len(_T_975):
        return _T_975[degrees_of_freedom - 1]
    z, df = _Z_975, degrees_of_freedom
    return z + (z**3 + z) / (4 * df) + (5 * z**5 + 16 * z**3 + 3 * z) / (96 * df**2)


def _root_sum_of_squares(values: List[fractions.Fraction]) -> float:
    """``sqrt(sum(v**2))`` for exact values, without overflow or underflow.

    The values are divided by a power of two near the largest magnitude before
    they become floats, and the root is scaled back at the end. A root beyond
    the float range is returned as ``inf``.
    """
    largest = max(abs(value) for value in values)
    if largest == 0:
        return 0.0
    exponent = largest.numerator.bit_length() - largest.denominator.bit_length()
    scale = fractions.Fraction(2) ** exponent
    root = math.sqrt(math.fsum(float(value / scale) ** 2 for value in values))
    try:
        return math.ldexp(root, exponent)
    except OverflowError:
        return math.inf


def item_clustered_ci(
    item_values: Iterable[List[float]],
) -> Optional[Tuple[float, float]]:
    """95% confidence interval for the mean of all values, clustered by item.

    Uses the cluster-robust standard error of the pooled mean with a t quantile
    on (items - 1) degrees of freedom. With one value per item this is the usual
    t interval for a mean; with the same number of values per item it is the t
    interval over the item means.

    The sums are exact (rational arithmetic, as ``statistics.mean`` uses), so
    scores near the float maximum cannot overflow, small terms are not lost to
    cancellation, and the interval is centered on the same mean that
    ``statistics.mean`` reports. A bound beyond the float range is returned as
    ``-inf`` or ``inf``. Returns None if fewer than 2 items have values, if
    any value is not finite, or if every item has the same mean: the interval's
    width comes from how much item means vary, so with no variation it would be
    a single point that claims more certainty than the items can give.
    """
    item_lists = [list(values) for values in item_values if values]
    if len(item_lists) < 2:
        return None
    if not all(math.isfinite(value) for values in item_lists for value in values):
        return None
    zero = fractions.Fraction(0)
    totals = [sum(map(fractions.Fraction, values), zero) for values in item_lists]
    sizes = [len(values) for values in item_lists]
    items, count = len(totals), sum(sizes)
    mean = sum(totals, zero) / count
    # Each item's share of the deviation of the pooled mean.
    deviations = [(total - size * mean) / count for total, size in zip(totals, sizes)]
    if not any(deviations):
        return None
    standard_error = math.sqrt(items / (items - 1)) * _root_sum_of_squares(deviations)
    half_width = t_quantile_975(items - 1) * standard_error
    center = float(mean)
    return center - half_width, center + half_width


def calculate_aggregated_statistics(
    evaluation_results: List[test_result.TestResult],
    *,
    failed_count_incomplete: bool = False,
) -> Dict[str, ScoreStatistics]:
    """
    Calculate mean, max, and min scores for each score name in the evaluation test results,
    with a 95% confidence interval for the mean that is clustered by dataset item.

    A score whose metric reported ``scoring_failed`` is not part of the statistics.
    The engine records ``0.0`` for such a score, so averaging it in would present a
    metric that crashed as one that deliberately scored zero. What is left out is
    now reported rather than silently shrinking the denominator:
    ``ScoreStatistics.failed_count`` says how many of that metric's scores were
    dropped for that reason, so a mean over 5 survivors can no longer be read as
    a mean over 10 scores.

    A metric whose every score failed has no denominator to average, so it stays
    out of the returned dictionary; a single WARNING per session points at
    ``ScoreStatistics.failed_count`` when that happens. Scores dropped because
    their value is not a finite number are not counted here; that exclusion is
    unchanged by this function's failure accounting.

    Args:
        evaluation_results: List of TestResult objects to be aggregated
        failed_count_incomplete: Whether prior trials in ``evaluation_results``
            were reconstructed without unpersisted scoring failures (e.g. from
            ``evaluate_resume``), making ``failed_count`` a lower bound.

    Returns:
        Dict mapping score names to their aggregated statistics
    """
    if not evaluation_results:
        return {}

    # Group scores by name across all trials
    scores_by_name = defaultdict(list)
    scores_by_name_and_item: Dict[str, Dict[str, List[float]]] = defaultdict(
        lambda: defaultdict(list)
    )
    failed_by_name: Dict[str, int] = defaultdict(int)

    for test_result_ in evaluation_results:
        for score_result in test_result_.score_results:
            if score_result.scoring_failed:
                failed_by_name[score_result.name] += 1
                continue

            # Only include successful scores with valid values, as plain floats:
            # `statistics` can't mix numpy scalars with floats.
            if is_valid_score_value(score_result.value):
                scores_by_name[score_result.name].append(float(score_result.value))
                scores_by_name_and_item[score_result.name][
                    test_result_.test_case.dataset_item_id
                ].append(float(score_result.value))

    if failed_by_name:
        _logging.log_once_at_level(logging.WARNING, FAILED_SCORES_MESSAGE, LOGGER)
    if failed_count_incomplete:
        _logging.log_once_at_level(
            logging.WARNING, INCOMPLETE_FAILED_COUNTS_MESSAGE, LOGGER
        )

    # Calculate aggregated statistics for each score name
    aggregated_scores = {}
    for score_name, values in scores_by_name.items():
        if values:
            std = statistics.stdev(values) if len(values) >= 2 else None
            ci = item_clustered_ci(scores_by_name_and_item[score_name].values())

            aggregated_scores[score_name] = ScoreStatistics(
                mean=statistics.mean(values),
                max=max(values),
                min=min(values),
                values=values.copy(),  # Store the actual values used
                std=std,
                failed_count=failed_by_name.get(score_name, 0),
                failed_count_incomplete=failed_count_incomplete,
                ci_low=ci[0] if ci is not None else None,
                ci_high=ci[1] if ci is not None else None,
            )

    return aggregated_scores


def is_valid_score_value(value: Any) -> bool:
    """Check if a score value is valid for statistical calculations.

    Any finite real number is, including numpy scalars such as ``np.float32``
    and ``np.int64``.
    """
    return isinstance(value, numbers.Real) and math.isfinite(value)
