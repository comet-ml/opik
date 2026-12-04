"""How a judge's labels compare with the agreement humans reach among themselves."""

from __future__ import annotations

import random
from collections import Counter
from typing import Any, Hashable, List, Sequence

from opik.evaluation.metrics.base_metric import BaseMetric
from opik.evaluation.metrics.score_result import ScoreResult
from opik.exceptions import MetricComputationError


class JudgeHumanAgreement(BaseMetric):
    """
    Compare an LLM judge with the human raters it is meant to stand in for.

    A judge that agrees with people 80% of the time may be as good as a person or
    much worse: it depends on how often the people agree with each other. For each
    item the judge's label is compared with every human label (judge agreement), and
    each human label with the other humans' labels on the same item (human
    agreement). Both are averaged over items, so the judge is held to the ceiling
    set by the same raters on the same items.

    The score is the human-ceiling agreement, ``(J - C) / (H - C)``, where ``J`` is
    judge agreement, ``H`` human agreement and ``C`` the agreement two labels drawn
    at random from the pooled human labels would reach by chance. ``1.0`` means the
    judge agrees with the raters as often as they agree with each other, ``0.0``
    means no better than chance.

    ``metadata`` also carries a replacement check: a seeded bootstrap over items
    gives a one-sided lower bound for ``J - H``, and ``can_replace_a_human`` is true
    when that bound is above ``-margin``.

    The ceiling follows He et al., "When Agreement Hides Disagreement" (arXiv
    2611.40719); the replacement check is a simplified, item-level version of the
    non-inferiority test in Omar et al., "AltRA-Test" (arXiv 2611.26073).

    Args:
        margin: Largest shortfall of judge agreement below human agreement that still
            counts as able to replace a human. Defaults to ``0.05``.
        confidence_level: One-sided confidence level of the replacement check.
            Defaults to ``0.95``.
        n_resamples: Bootstrap resamples. Defaults to ``2000``.
        seed: Bootstrap seed, so the same labels give the same result. Defaults to ``0``.
        name: Display name for the metric result.
        track: Whether to automatically track metric results. Defaults to ``True``.
        project_name: Optional tracking project name. Defaults to ``None``.

    Example:
        >>> from opik.evaluation.metrics import JudgeHumanAgreement
        >>> metric = JudgeHumanAgreement()
        >>> result = metric.score(
        ...     judge_labels=["pass", "fail", "pass", "pass"],
        ...     human_labels=[
        ...         ["pass", "pass", "fail"],
        ...         ["fail", "fail", "fail"],
        ...         ["pass", "pass", "pass"],
        ...         ["fail", "pass", "fail"],
        ...     ],
        ... )
        >>> result.metadata["judge_agreement"]
        0.75
    """

    def __init__(
        self,
        margin: float = 0.05,
        confidence_level: float = 0.95,
        n_resamples: int = 2000,
        seed: int = 0,
        name: str = "judge_human_agreement_metric",
        track: bool = True,
        project_name: str | None = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        if not 0.0 < confidence_level < 1.0:
            raise ValueError("confidence_level must be between 0 and 1.")
        if margin < 0.0:
            raise ValueError("margin must not be negative.")
        if n_resamples < 1:
            raise ValueError("n_resamples must be at least 1.")
        self._margin = margin
        self._confidence_level = confidence_level
        self._n_resamples = n_resamples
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
            human_labels: For each item, the labels given by two or more humans.
        """
        if judge_labels is None or human_labels is None:
            raise MetricComputationError(
                "judge_labels and human_labels are both required."
            )
        if any(labels is None for labels in human_labels):
            raise MetricComputationError(
                "Every item needs at least two human labels to measure human agreement."
            )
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

        judge_per_item: List[float] = []
        human_per_item: List[float] = []
        for judge, humans in zip(judge_labels, human_labels):
            judge_per_item.append(sum(judge == h for h in humans) / len(humans))
            n = len(humans)
            pairs = sum(
                humans[k] == humans[m] for k in range(n) for m in range(n) if k != m
            )
            human_per_item.append(pairs / (n * (n - 1)))

        judge_agreement = _mean(judge_per_item)
        human_agreement = _mean(human_per_item)
        pooled = Counter(label for humans in human_labels for label in humans)
        total = sum(pooled.values())
        chance_agreement = sum((count / total) ** 2 for count in pooled.values())

        if human_agreement <= chance_agreement:
            raise MetricComputationError(
                "Human agreement is no better than chance, so there is no ceiling "
                "to compare the judge with."
            )
        ceiling = (judge_agreement - chance_agreement) / (
            human_agreement - chance_agreement
        )

        differences = [j - h for j, h in zip(judge_per_item, human_per_item)]
        lower_bound = _bootstrap_lower_bound(
            differences, self._confidence_level, self._n_resamples, self._seed
        )
        can_replace = lower_bound > -self._margin

        return ScoreResult(
            value=ceiling,
            name=self.name,
            reason=(
                f"Judge agreement {judge_agreement:.3f} against human agreement "
                f"{human_agreement:.3f} (chance {chance_agreement:.3f}); "
                f"human-ceiling agreement {ceiling:.3f}."
            ),
            metadata={
                "judge_agreement": judge_agreement,
                "human_agreement": human_agreement,
                "chance_agreement": chance_agreement,
                "difference": judge_agreement - human_agreement,
                "difference_lower_bound": lower_bound,
                "margin": self._margin,
                "can_replace_a_human": can_replace,
                "n_items": len(judge_labels),
            },
        )


def _mean(values: Sequence[float]) -> float:
    return sum(values) / len(values)


def _bootstrap_lower_bound(
    values: Sequence[float], confidence_level: float, n_resamples: int, seed: int
) -> float:
    rng = random.Random(seed)
    n = len(values)
    means = sorted(
        _mean([values[rng.randrange(n)] for _ in range(n)]) for _ in range(n_resamples)
    )
    index = int((1.0 - confidence_level) * n_resamples)
    return means[min(index, n_resamples - 1)]
