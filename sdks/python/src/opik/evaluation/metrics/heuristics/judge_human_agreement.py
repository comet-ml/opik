"""How a judge's labels compare with the agreement humans reach among themselves."""

from __future__ import annotations

import math
import numbers
import random
from collections import Counter
from collections.abc import Mapping
from typing import Any, Hashable, List, Literal, Optional, Sequence

from opik.evaluation.metrics.base_metric import BaseMetric
from opik.evaluation.metrics.score_result import ScoreResult
from opik.exceptions import MetricComputationError

# Differences in R_i - C_i smaller than this are rounding, not human agreement.
_WEIGHT_TOLERANCE = 1e-12

_SHAPE_HINT = (
    "human_labels must hold one list of human labels per item, for example "
    '[["pass", "fail"], ["pass", "pass"]].'
)


class JudgeHumanAgreement(BaseMetric):
    """
    Compare an LLM judge with the human raters it is meant to stand in for.

    A judge that agrees with people 80% of the time may be as good as a person or
    much worse: it depends on how often the people agree with each other. This
    metric holds the judge to the agreement the same raters reach on the same
    items.

    This is a dataset-level metric: pass every item's labels in one call, like
    ``CorpusBLEU``, rather than using it per item in ``evaluate``. A single item
    never has human agreement above the random reference, so it always raises.

    The score is the Human-Ceiling Agreement (HCA, Eq. 8 in He et al.). For each
    item ``i`` it uses three average distances: ``D_i`` between the judge and each
    human, ``C_i`` between distinct humans, and ``R_i`` between each human and a
    random scorer that draws labels from the overall frequency of the human labels
    across all items. Each item is weighted by ``w_i = max(0, R_i - C_i)``, so
    items where humans agree no better than the random scorer drop out and items
    with strong consensus count more. Differences below ``1e-12`` count as zero, so
    floating-point rounding cannot create a weight::

        HCA = sum(w_i * (R_i - D_i)) / sum(w_i * (R_i - C_i))

    ``1.0`` means the judge is as close to the humans as they are to each other.
    ``0.0`` means it is only as close as the random scorer above. The score is
    not bounded to ``[0, 1]``: it is negative when the judge is further from the
    humans than the random scorer, and above ``1.0`` when it is closer to them than
    they are to each other.

    With ``scale="nominal"`` (the default) the distance between two labels is 0
    when they match and 1 otherwise. With ``scale="ordinal"`` labels must be
    numbers and the distance is their absolute difference, as in the paper.

    ``metadata`` also carries a replacement check, a simplified, item-level
    version of the non-inferiority test in Omar et al., "AltRA-Test" (arXiv
    2611.26073). A seeded bootstrap over items gives a one-sided lower bound for
    the mean of ``C_i - D_i``, and ``can_replace_a_human`` is true when that bound
    is above ``-margin``. With fewer than ``min_items`` items the check is not
    made and ``can_replace_a_human`` is ``None``.

    Reference: He et al., "When Agreement Hides Disagreement" (arXiv 2611.40719).

    Args:
        scale: ``"nominal"`` for exact-match distances or ``"ordinal"`` for
            absolute differences between numeric labels. Defaults to ``"nominal"``.
        margin: Largest shortfall, in units of distance, of the judge below the
            humans that still counts as able to replace a human. Defaults to
            ``0.05``.
        confidence_level: One-sided confidence level of the replacement check.
            Defaults to ``0.95``.
        n_resamples: Bootstrap resamples. Defaults to ``2000``.
        min_items: Fewest items for the replacement check. The AltRA-Test authors
            report that about 100 items often suffice. Defaults to ``100``.
        seed: Bootstrap seed, so the same labels give the same result. Defaults to ``0``.
        name: Display name for the metric result.
        track: Whether to automatically track metric results. Defaults to ``True``.
        project_name: Optional tracking project name. Defaults to ``None``.

    Example:
        >>> from opik.evaluation.metrics import JudgeHumanAgreement
        >>> metric = JudgeHumanAgreement()
        >>> result = metric.score(
        ...     judge_labels=["pass", "fail", "pass", "pass", "fail"],
        ...     human_labels=[
        ...         ["pass", "pass", "pass"],
        ...         ["fail", "fail", "fail"],
        ...         ["pass", "pass", "fail"],
        ...         ["fail", "fail", "pass"],
        ...         ["pass", "pass", "pass"],
        ...     ],
        ... )
        >>> round(result.value, 3)
        0.412
    """

    def __init__(
        self,
        scale: Literal["nominal", "ordinal"] = "nominal",
        margin: float = 0.05,
        confidence_level: float = 0.95,
        n_resamples: int = 2000,
        min_items: int = 100,
        seed: int = 0,
        name: str = "judge_human_agreement_metric",
        track: bool = True,
        project_name: Optional[str] = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        if scale not in ("nominal", "ordinal"):
            raise ValueError('scale must be "nominal" or "ordinal".')
        if not 0.0 < confidence_level < 1.0:
            raise ValueError("confidence_level must be between 0 and 1.")
        if margin < 0.0:
            raise ValueError("margin must not be negative.")
        if n_resamples < 1:
            raise ValueError("n_resamples must be at least 1.")
        if min_items < 2:
            raise ValueError("min_items must be at least 2.")
        self._scale = scale
        self._margin = margin
        self._confidence_level = confidence_level
        self._n_resamples = n_resamples
        self._min_items = min_items
        self._seed = seed

    def score(
        self,
        judge_labels: Sequence[Hashable],
        human_labels: Sequence[Sequence[Hashable]],
        **ignored_kwargs: Any,
    ) -> ScoreResult:
        """
        Args:
            judge_labels: The judge's label for each item.
            human_labels: For each item, a list of the labels given by two or more
                humans.
        """
        judge_labels, human_labels = self._validate(judge_labels, human_labels)
        distance = _nominal_distance if self._scale == "nominal" else _ordinal_distance

        pooled = Counter(label for humans in human_labels for label in humans)
        total = sum(pooled.values())
        frequencies = [(label, count / total) for label, count in pooled.items()]

        judge_distances: List[float] = []
        human_distances: List[float] = []
        random_distances: List[float] = []
        for judge, humans in zip(judge_labels, human_labels):
            n = len(humans)
            judge_distances.append(sum(distance(judge, h) for h in humans) / n)
            human_distances.append(
                sum(
                    distance(humans[k], humans[m])
                    for k in range(n)
                    for m in range(n)
                    if k != m
                )
                / (n * (n - 1))
            )
            random_distances.append(
                sum(p * sum(distance(c, h) for h in humans) / n for c, p in frequencies)
            )

        weights = [
            r - c if r - c > _WEIGHT_TOLERANCE else 0.0
            for r, c in zip(random_distances, human_distances)
        ]
        # Wherever w_i is positive it equals R_i - C_i, so this is the
        # denominator of Eq. 8, sum(w_i * (R_i - C_i)).
        denominator = sum(w * w for w in weights)
        if denominator <= 0.0:
            raise MetricComputationError(
                "No item has human agreement above the random reference, so there "
                "is no ceiling to compare the judge with. This metric scores a "
                "whole dataset in one call."
            )
        numerator = sum(
            w * (r - d) for w, r, d in zip(weights, random_distances, judge_distances)
        )
        hca = numerator / denominator

        differences = [c - d for c, d in zip(human_distances, judge_distances)]
        n_items = len(differences)
        lower_bound: Optional[float] = None
        can_replace: Optional[bool] = None
        if n_items >= self._min_items:
            lower_bound = _bootstrap_lower_bound(
                differences, self._confidence_level, self._n_resamples, self._seed
            )
            can_replace = lower_bound > -self._margin

        judge_distance = _mean(judge_distances)
        human_distance = _mean(human_distances)
        random_distance = _mean(random_distances)
        return ScoreResult(
            value=hca,
            name=self.name,
            reason=(
                f"Mean distance to the humans: judge {judge_distance:.3f}, other "
                f"humans {human_distance:.3f}, random scorer {random_distance:.3f}; "
                f"Human-Ceiling Agreement {hca:.3f}."
            ),
            metadata={
                "judge_distance": judge_distance,
                "human_distance": human_distance,
                "random_distance": random_distance,
                "weighted_items": sum(w > 0.0 for w in weights),
                "difference": _mean(differences),
                "difference_lower_bound": lower_bound,
                "margin": self._margin,
                "can_replace_a_human": can_replace,
                "n_items": n_items,
                "scale": self._scale,
            },
        )

    def _validate(
        self,
        judge_labels: Sequence[Hashable],
        human_labels: Sequence[Sequence[Hashable]],
    ) -> tuple[List[Hashable], List[List[Hashable]]]:
        """Check the inputs and return them as plain lists, indexed by position."""
        if judge_labels is None or human_labels is None:
            raise MetricComputationError(
                "judge_labels and human_labels are both required."
            )
        if not _is_label_list(judge_labels) or not _is_label_list(human_labels):
            raise MetricComputationError(
                "judge_labels and human_labels must be lists or arrays, not strings, "
                "mappings or single values. " + _SHAPE_HINT
            )
        for labels in human_labels:
            if labels is None:
                raise MetricComputationError(
                    "Every item needs at least two human labels to measure human "
                    "agreement."
                )
            if not _is_label_list(labels):
                raise MetricComputationError(_SHAPE_HINT)
        if len(judge_labels) != len(human_labels):
            raise MetricComputationError(
                "judge_labels and human_labels must have one entry per item."
            )
        if len(judge_labels) == 0:
            raise MetricComputationError("At least one item is required.")
        if any(len(labels) < 2 for labels in human_labels):
            raise MetricComputationError(
                "Every item needs at least two human labels to measure human agreement."
            )
        judge_list: List[Hashable] = list(judge_labels)
        human_lists: List[List[Hashable]] = [list(labels) for labels in human_labels]
        if not all(
            _is_hashable(label)
            for label in judge_list + [h for hs in human_lists for h in hs]
        ):
            raise MetricComputationError(
                "Each label must be a single value such as a string or a number. "
                + _SHAPE_HINT
            )
        if self._scale == "ordinal":
            labels = judge_list + [h for hs in human_lists for h in hs]
            if not all(_is_number(label) for label in labels):
                raise MetricComputationError(
                    'scale="ordinal" needs numeric labels, such as ratings from 1 to 5.'
                )
            if not all(math.isfinite(float(label)) for label in labels):  # type: ignore[arg-type]
                raise MetricComputationError(
                    'scale="ordinal" needs finite ratings; NaN or infinite values '
                    "usually mean a missing rating."
                )
        return judge_list, human_lists


def _nominal_distance(a: Hashable, b: Hashable) -> float:
    return 0.0 if a == b else 1.0


def _ordinal_distance(a: Any, b: Any) -> float:
    # Fixed-width integral subtraction can wrap before abs() sees it.
    # Only promote integral pairs to preserve mixed/float arithmetic.
    if isinstance(a, numbers.Integral) and isinstance(b, numbers.Integral):
        return float(abs(int(a) - int(b)))
    return float(abs(a - b))


def _is_label_list(value: Any) -> bool:
    """A list, tuple, array or Series of labels: not a string or a mapping."""
    return (
        not isinstance(value, (str, bytes, Mapping))
        and hasattr(value, "__len__")
        and hasattr(value, "__getitem__")
    )


def _is_hashable(value: Any) -> bool:
    try:
        hash(value)
    except TypeError:
        return False
    return True


def _is_number(value: Any) -> bool:
    return isinstance(value, numbers.Real) and not isinstance(value, bool)


def _mean(values: Sequence[float]) -> float:
    return sum(values) / len(values)


def _bootstrap_lower_bound(
    values: Sequence[float], confidence_level: float, n_resamples: int, seed: int
) -> float:
    rng = random.Random(seed)
    n = len(values)
    means = sorted(_mean(rng.choices(values, k=n)) for _ in range(n_resamples))
    index = int((1.0 - confidence_level) * n_resamples)
    return means[min(index, n_resamples - 1)]
