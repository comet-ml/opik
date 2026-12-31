"""LLM Juries: aggregate heterogeneous judges into a consensus score."""

from __future__ import annotations

from typing import Any, Dict, Iterable, List, Optional

from opik.evaluation import types as evaluation_types
from opik.evaluation.metrics import arguments_helpers, arguments_validator
from opik.evaluation.metrics.base_metric import BaseMetric
from opik.evaluation.metrics.score_result import ScoreResult
import opik.exceptions as exceptions


def _attribute_scores(scores: List[ScoreResult]) -> Dict[str, float]:
    """Key every vote, so the reported votes always match the averaged ones.

    Judges routinely share a score name: ``GEval`` defaults to
    ``"g_eval_metric"``, and running one preset over two models keeps a single
    name. A ``{name: value}`` mapping would then keep only the last vote for
    that name and report fewer judges than ``reason`` counts.
    """
    attributed: Dict[str, float] = {}
    votes_per_name: Dict[str, int] = {}
    for result in scores:
        count = votes_per_name.get(result.name, 0) + 1
        votes_per_name[result.name] = count
        key = result.name if count == 1 else f"{result.name}#{count}"
        while key in attributed:  # a score may itself be named ``foo#2``
            count += 1
            votes_per_name[result.name] = count
            key = f"{result.name}#{count}"
        attributed[key] = result.value
    return attributed


class LLMJuriesJudge(BaseMetric, arguments_validator.ScoreArgumentsValidator):
    """
    Aggregate multiple judge metrics into a consensus score.

    Args:
        judges: Iterable of judge metrics to execute for consensus.
        name: Display name for the aggregated result. Defaults to
            ``"llm_juries_judge"``.
        track: Whether to automatically track results. Defaults to ``True``.
        project_name: Optional tracking project name. Defaults to ``None``.

    Example:
        >>> from opik.evaluation.metrics import LLMJuriesJudge, ComplianceRiskJudge
        >>> juries = LLMJuriesJudge(judges=[ComplianceRiskJudge(model="gpt-4")])
        >>> result = juries.score(output="Financial guarantees provided.")  # doctest: +SKIP
        >>> result.value  # doctest: +SKIP
        0.6
    """

    def __init__(
        self,
        judges: Iterable[BaseMetric],
        name: str = "llm_juries_judge",
        track: bool = True,
        project_name: Optional[str] = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        self._judges = list(judges)
        if not self._judges:
            raise ValueError("LLMJuriesJudge requires at least one judge metric.")

    def score(self, *args: Any, **kwargs: Any) -> ScoreResult:
        """
        Returns:
            A ``ScoreResult`` whose ``metadata["judge_scores"]`` holds one entry
            per vote that contributed to the average.

        Raises:
            MetricComputationError: If a judge returns a failed score, an
                unsupported result type, or a value outside [0, 1] (including
                NaN), or no scores are produced. Failed scores are not valid
                votes in the average.
        """
        precomputed: Optional[Dict[BaseMetric, ScoreResult]] = kwargs.pop(
            "precomputed", None
        )
        scores: List[ScoreResult] = []
        for judge in self._judges:
            if precomputed is not None and judge in precomputed:
                raw_result: Any = precomputed[judge]
            else:
                # The jury accepts `**kwargs`, so it is offered every dataset key.
                # Narrow them per judge, as `AggregatedMetric` does, or a judge that
                # declares only what it needs fails with an `unexpected keyword
                # argument` TypeError.
                positional_arguments, keyword_arguments = (
                    arguments_helpers.select_score_arguments(
                        score_function=judge.score,
                        kwargs=kwargs,
                        score_name=judge.name,
                        args=args,
                    )
                )
                raw_result = judge.score(
                    *args, *positional_arguments, **keyword_arguments
                )
            judge_results = raw_result if isinstance(raw_result, list) else [raw_result]

            for result in judge_results:
                if not isinstance(result, ScoreResult):
                    raise exceptions.MetricComputationError(
                        f"Judge {judge.name} returned unexpected result type {type(result)!r}"
                    )
                if result.scoring_failed:
                    raise exceptions.MetricComputationError(
                        f"Judge {judge.name} returned a failed score '{result.name}': "
                        f"{result.reason}"
                    )
                if not 0 <= result.value <= 1:
                    raise exceptions.MetricComputationError(
                        f"Judge {judge.name} returned out-of-range score {result.value}"
                    )
                scores.append(result)

        if not scores:
            raise exceptions.MetricComputationError("No judge scores produced")

        average = sum(res.value for res in scores) / len(scores)
        metadata = {
            "judge_scores": _attribute_scores(scores),
        }
        reason = f"Averaged {len(scores)} judge scores"
        return ScoreResult(
            value=average, name=self.name, reason=reason, metadata=metadata
        )

    def validate_score_arguments(
        self,
        score_kwargs: Dict[str, Any],
        key_mapping: Optional[evaluation_types.ScoringKeyMappingType],
    ) -> None:
        # Runs before any judge is called, so a key that one judge is missing is
        # reported by name without paying for the judges ahead of it.
        for judge in self._judges:
            arguments_validator.validate_score_arguments(
                metric=judge,
                kwargs=score_kwargs,
                scoring_key_mapping=key_mapping,
            )
