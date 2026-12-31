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


def pass_k(
    *, metric_name: str, k: int, threshold: float = 0.5
) -> "types.ExperimentScoreFunction":
    """Experiment-level chance of passing in ``k`` trials, for
    ``evaluate(experiment_scoring_functions=..., trial_count=N)``, N >= ``k``.

    Returns two scores, both averaged over dataset items.
    ``<metric_name>_pass_at_<k>`` (pass@k) is the chance that at least one of
    ``k`` trials passes, ``<metric_name>_pass_hat_<k>`` (pass^k) that all of
    them do, a value at or above ``threshold`` being a pass. For one item, each
    is the share of all groups of ``k`` of its trials for which that holds.
    Failed and non-finite scores are left out, and so are items with fewer than
    ``k`` usable trials; with no item left, both scores are failed. A trial
    whose metric returned several scores under the name counts once, with their
    mean.
    """
    _validate(metric_name, threshold)
    if isinstance(k, bool) or not isinstance(k, int) or k < 1:
        raise ValueError(f"k must be an integer of 1 or more, got {k!r}")
    at_name = f"{metric_name}_pass_at_{k}"
    hat_name = f"{metric_name}_pass_hat_{k}"

    def score(
        test_results: List["test_result.TestResult"],
    ) -> List[score_result.ScoreResult]:
        item_values = _item_scores.values_by_item(test_results, metric_name)
        compared = [values for values in item_values.values() if len(values) >= k]
        metadata = {
            "items": len(compared),
            "skipped_items": len(item_values) - len(compared),
            "k": k,
            "threshold": threshold,
        }

        if not compared:
            reason = _item_scores.missing_score_reason(test_results, metric_name) or (
                f"No dataset item has {k} or more usable {metric_name!r} scores. "
                f"Run the evaluation with trial_count of {k} or more; failed and "
                f"non-finite scores don't count."
            )
            LOGGER.warning(
                "pass@k and pass^k scores for %r failed: %s", metric_name, reason
            )
            return [
                score_result.ScoreResult(
                    name=name,
                    value=0.0,
                    reason=reason,
                    metadata=metadata,
                    scoring_failed=True,
                )
                for name in (at_name, hat_name)
            ]

        any_pass = []
        all_pass = []
        for values in compared:
            passes = sum(1 for value in values if value >= threshold)
            groups = math.comb(len(values), k)
            any_pass.append(1 - math.comb(len(values) - passes, k) / groups)
            all_pass.append(math.comb(passes, k) / groups)

        return [
            score_result.ScoreResult(
                name=at_name,
                value=statistics.fmean(any_pass),
                reason=f"Chance that at least one of {k} trials passes, "
                f"averaged over {len(compared)} items",
                metadata=metadata,
            ),
            score_result.ScoreResult(
                name=hat_name,
                value=statistics.fmean(all_pass),
                reason=f"Chance that all of {k} trials pass, "
                f"averaged over {len(compared)} items",
                metadata=metadata,
            ),
        ]

    return score
