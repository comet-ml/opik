import dataclasses
import logging
import math
import numbers
import statistics
from collections import defaultdict
from typing import Any, List, Optional, Dict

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


def calculate_aggregated_statistics(
    evaluation_results: List[test_result.TestResult],
    *,
    failed_count_incomplete: bool = False,
) -> Dict[str, ScoreStatistics]:
    """
    Calculate mean, max, and min scores for each score name in the evaluation test results.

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

            aggregated_scores[score_name] = ScoreStatistics(
                mean=statistics.mean(values),
                max=max(values),
                min=min(values),
                values=values.copy(),  # Store the actual values used
                std=std,
                failed_count=failed_by_name.get(score_name, 0),
                failed_count_incomplete=failed_count_incomplete,
            )

    return aggregated_scores


def is_valid_score_value(value: Any) -> bool:
    """Check if a score value is valid for statistical calculations.

    Any finite real number is, including numpy scalars such as ``np.float32``
    and ``np.int64``.
    """
    return isinstance(value, numbers.Real) and math.isfinite(value)
