import logging
import math
import numbers
import statistics
from typing import List, TYPE_CHECKING

from opik.evaluation.metrics import score_result

from . import _item_scores

if TYPE_CHECKING:
    from opik.evaluation import test_result, types

LOGGER = logging.getLogger(__name__)


def _validate(metric_name: str, threshold: float) -> None:
    if not isinstance(metric_name, str) or not metric_name.strip():
        raise ValueError("metric_name must be a non-empty string")
    # bool is a numbers.Real, but True as a threshold is almost always a typo.
    if (
        isinstance(threshold, bool)
        or not isinstance(threshold, numbers.Real)
        or not math.isfinite(threshold)
    ):
        raise ValueError(f"threshold must be a finite number, got {threshold!r}")


def _no_comparison_reason(
    test_results: List["test_result.TestResult"], metric_name: str
) -> str:
    return _item_scores.missing_score_reason(test_results, metric_name) or (
        f"No dataset item has two or more usable {metric_name!r} scores, so "
        f"there are no trials to compare. Run the evaluation with trial_count "
        f"of 2 or more; failed and non-finite scores don't count."
    )


def flakiness(
    *, metric_name: str, threshold: float = 0.5
) -> "types.ExperimentScoreFunction":
    """Experiment-level flakiness of one metric across trials, for
    ``evaluate(experiment_scoring_functions=..., trial_count=N)``.

    Returns two scores. ``<metric_name>_flaky_item_rate`` is the share of
    dataset items whose trials both passed and failed, a value at or above
    ``threshold`` being a pass. ``<metric_name>_trial_std`` is the mean, over
    items, of the sample standard deviation of the metric across that item's
    trials. Failed and non-finite scores are left out, and so are items with
    fewer than two usable trials; with no item left, both scores are failed.
    A trial whose metric returned several scores under the name counts once,
    with their mean.
    """
    _validate(metric_name, threshold)
    rate_name = f"{metric_name}_flaky_item_rate"
    std_name = f"{metric_name}_trial_std"

    def score(
        test_results: List["test_result.TestResult"],
    ) -> List[score_result.ScoreResult]:
        item_values = _item_scores.values_by_item(test_results, metric_name)
        repeated = [values for values in item_values.values() if len(values) > 1]
        skipped = len(item_values) - len(repeated)

        flaky = sum(
            1
            for values in repeated
            if len({value >= threshold for value in values}) > 1
        )
        metadata = {
            "items": len(repeated),
            "flaky_items": flaky,
            "skipped_items": skipped,
            "threshold": threshold,
        }

        if not repeated:
            reason = _no_comparison_reason(test_results, metric_name)
            LOGGER.warning("Flakiness scores for %r failed: %s", metric_name, reason)
            return [
                score_result.ScoreResult(
                    name=name,
                    value=0.0,
                    reason=reason,
                    metadata=metadata,
                    scoring_failed=True,
                )
                for name in (rate_name, std_name)
            ]
        return [
            score_result.ScoreResult(
                name=rate_name,
                value=flaky / len(repeated),
                reason=f"{flaky} of {len(repeated)} items flipped between "
                f"pass and fail across trials",
                metadata=metadata,
            ),
            score_result.ScoreResult(
                name=std_name,
                value=statistics.fmean(statistics.stdev(values) for values in repeated),
                reason=f"Mean per-item standard deviation of {metric_name!r} "
                f"across trials, over {len(repeated)} items",
                metadata=metadata,
            ),
        ]

    return score
