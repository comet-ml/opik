import itertools
import logging
import math
import random
import statistics
from typing import Dict, List, TYPE_CHECKING, Union

from opik.evaluation import score_statistics
from opik.evaluation.metrics import score_result

from . import _item_scores

if TYPE_CHECKING:
    from opik.evaluation import evaluation_result, test_result, types

LOGGER = logging.getLogger(__name__)

# Up to this many changed items, all 2**n sign patterns are enumerated.
_MAX_EXACT_ITEMS = 16
_SAMPLED_PATTERNS = 10_000
_LOWEST_BIT = bytes(value & 1 for value in range(256))


def _item_means(
    test_results: List["test_result.TestResult"], metric_name: str
) -> Dict[str, float]:
    item_values = _item_scores.values_by_item(test_results, metric_name)
    return {
        item_id: statistics.fmean(values)
        for item_id, values in item_values.items()
        if values
    }


def _difference(value: float, baseline_value: float) -> float:
    # Means of the same trial values can differ in the last digits as floats.
    if math.isclose(value, baseline_value, rel_tol=1e-9, abs_tol=1e-12):
        return 0.0
    return value - baseline_value


def _sign_flip_p_value(differences: List[float]) -> float:
    """Two-sided p-value of the paired sign-flip test.

    If the two experiments were equally good, each item's difference would be as
    likely to point one way as the other. The p-value is the share of sign
    patterns whose total is at least as far from zero as the observed one.
    """
    # An unchanged item adds 0 whatever its sign, so it cannot move the total.
    sizes = [abs(difference) for difference in differences if difference != 0]
    # Totals that are equal on paper can differ in the last digits as floats.
    tolerance = 1e-9 * sum(sizes)
    observed = abs(sum(differences)) - tolerance

    if len(sizes) <= _MAX_EXACT_ITEMS:
        totals = [0.0]
        for size in sizes:
            totals = [total + sign for total in totals for sign in (size, -size)]
        return sum(1 for total in totals if abs(total) >= observed) / len(totals)

    # Seeded, so the same two experiments always give the same result.
    generator = random.Random(0)
    all_plus = sum(sizes)
    at_least_as_far = 0
    for _ in range(_SAMPLED_PATTERNS):
        # One random byte per item, reduced to 0 or 1: the items to turn negative.
        negative = generator.randbytes(len(sizes)).translate(_LOWEST_BIT)
        total = all_plus - 2 * sum(itertools.compress(sizes, negative))
        if abs(total) >= observed:
            at_least_as_far += 1
    # The observed pattern is one of the possible ones, so it counts too and a
    # sampled p-value is never 0.
    return (at_least_as_far + 1) / (_SAMPLED_PATTERNS + 1)


def _baseline_test_results(
    baseline: Union[
        "evaluation_result.EvaluationResult", List["test_result.TestResult"]
    ],
) -> List["test_result.TestResult"]:
    if isinstance(baseline, (list, tuple)):
        return list(baseline)
    # Read by attribute: importing evaluation_result here would be circular.
    test_results = getattr(baseline, "test_results", None)
    if isinstance(test_results, list):
        return test_results
    raise ValueError(
        "baseline must be the EvaluationResult of an earlier run or its "
        f".test_results, got {type(baseline).__name__}"
    )


def versus_baseline(
    *,
    metric_name: str,
    baseline: Union[
        "evaluation_result.EvaluationResult", List["test_result.TestResult"]
    ],
) -> "types.ExperimentScoreFunction":
    """Experiment-level comparison of one metric with an earlier run on the same
    dataset items, for ``evaluate(experiment_scoring_functions=...)``.

    ``baseline`` is the earlier run's ``EvaluationResult``, or its
    ``test_results``.
    Returns two scores. ``<metric_name>_vs_baseline`` is the mean, over the items
    both runs scored, of this run's value minus the baseline's, so it is positive
    when the metric went up. ``<metric_name>_vs_baseline_p_value`` is the
    two-sided p-value of a paired sign-flip test: how often a difference at least
    this large would appear if neither run were better. With 2 or more items whose
    changes are not all equal, the difference score's metadata also has
    ``ci_low`` and ``ci_high``, a paired 95% t interval for the mean change over
    items. An item's value is its mean across trials. Failed and non-finite
    scores are left out, and so are items only one run scored; with no item
    left, both scores are failed.

    Raises:
        ValueError: If ``baseline`` is neither of the above, or has no usable
            score named ``metric_name``. This is checked here, before the new
            run starts.
    """
    baseline_results = _baseline_test_results(baseline)
    baseline_means = _item_means(baseline_results, metric_name)
    if not baseline_means:
        raise ValueError(
            "Can't compare with the baseline. "
            + (
                _item_scores.missing_score_reason(baseline_results, metric_name)
                or f"Every {metric_name!r} score in it is failed or not finite."
            )
        )
    difference_name = f"{metric_name}_vs_baseline"
    p_value_name = f"{metric_name}_vs_baseline_p_value"

    def score(
        test_results: List["test_result.TestResult"],
    ) -> List[score_result.ScoreResult]:
        means = _item_means(test_results, metric_name)
        paired = [item_id for item_id in means if item_id in baseline_means]
        differences = [
            _difference(means[item_id], baseline_means[item_id]) for item_id in paired
        ]

        all_items = {
            result.test_case.dataset_item_id
            for results in (baseline_results, test_results)
            for result in results
        }
        skipped = len(all_items) - len(paired)
        metadata: Dict[str, float] = {
            "items": len(paired),
            "higher_items": sum(1 for difference in differences if difference > 0),
            "lower_items": sum(1 for difference in differences if difference < 0),
            "skipped_items": skipped,
        }

        if not paired:
            reason = _item_scores.missing_score_reason(test_results, metric_name) or (
                f"No dataset item has a usable {metric_name!r} score in both runs, "
                f"so there is nothing to compare. Run both on the same dataset."
            )
            LOGGER.warning("Comparison of %r failed: %s", metric_name, reason)
            return [
                score_result.ScoreResult(
                    name=name,
                    value=0.0,
                    reason=reason,
                    metadata=metadata,
                    scoring_failed=True,
                )
                for name in (difference_name, p_value_name)
            ]

        metadata["baseline_mean"] = statistics.fmean(
            baseline_means[item_id] for item_id in paired
        )
        metadata["mean"] = statistics.fmean(means[item_id] for item_id in paired)
        # Paired t interval over items: one difference per item.
        ci = score_statistics.item_clustered_ci(
            [difference] for difference in differences
        )
        if ci is not None:
            metadata["ci_low"], metadata["ci_high"] = ci
        if skipped:
            LOGGER.warning(
                "Comparison of %r covers %d of %d items: the other %d have no "
                "usable score in one of the runs. If one run failed on the harder "
                "items, the comparison favours it.",
                metric_name,
                len(paired),
                len(all_items),
                skipped,
            )
        return [
            score_result.ScoreResult(
                name=difference_name,
                value=statistics.fmean(differences),
                reason=f"Mean change of {metric_name!r} over {len(paired)} items: "
                f"{metadata['higher_items']} higher, {metadata['lower_items']} "
                f"lower than in the baseline",
                metadata=metadata,
            ),
            score_result.ScoreResult(
                name=p_value_name,
                value=_sign_flip_p_value(differences),
                reason=f"Two-sided paired sign-flip test over {len(paired)} items",
                metadata=metadata,
            ),
        ]

    return score
