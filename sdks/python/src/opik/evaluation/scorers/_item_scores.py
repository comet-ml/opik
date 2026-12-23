import statistics
from typing import Dict, List, Optional, TYPE_CHECKING

from opik.evaluation import score_statistics
from opik.evaluation.metrics import score_result

if TYPE_CHECKING:
    from opik.evaluation import test_result


def is_usable(result: score_result.ScoreResult) -> bool:
    # The same test the run summary applies, so both agree on which scores count.
    return not result.scoring_failed and score_statistics.is_valid_score_value(
        result.value
    )


def missing_score_reason(
    test_results: List["test_result.TestResult"], metric_name: str
) -> Optional[str]:
    """Why no score can be read for ``metric_name``, or None if one is there."""
    names = {score.name for result in test_results for score in result.score_results}
    if metric_name in names:
        return None
    found = ", ".join(repr(name) for name in sorted(names)[:10]) or "none"
    return (
        f"No score named {metric_name!r} was found in the test results "
        f"(found: {found}). metric_name is the name the metric logs, which "
        f"may differ from its class: metrics.Equals() logs 'equals_metric'."
    )


def values_by_item(
    test_results: List["test_result.TestResult"], metric_name: str
) -> Dict[str, List[float]]:
    """The metric's value in each usable trial, per dataset item."""
    # Each TestResult is one trial. A metric whose score() returns a list adds
    # several records under one name to that trial, so the trial contributes one
    # value, the mean of its usable records. Every item seen is a key, with an
    # empty list if none of its trials has a usable value.
    item_values: Dict[str, List[float]] = {}
    for result in test_results:
        trial_values = item_values.setdefault(result.test_case.dataset_item_id, [])
        usable = [
            float(score.value)
            for score in result.score_results
            if score.name == metric_name and is_usable(score)
        ]
        if usable:
            trial_values.append(statistics.fmean(usable))
    return item_values
