import functools
import inspect
from typing import Any, Callable, Dict, Optional, List, Union

from opik.evaluation.metrics import arguments_helpers, base_metric, score_result

from . import scorer_function
from ...message_processing.emulation import models


class ScorerWrapperMetric(base_metric.BaseMetric):
    """
    A wrapper metric that adapts a ScorerFunction to the BaseMetric interface.

    This class allows using ScorerFunction instances as BaseMetric instances,
    providing compatibility between the two interfaces.

    Args:
        scorer: The ScorerFunction to wrap
        name: Optional name for the metric. If not provided, uses the class name.
        track: Whether to track the metric. Defaults to True.
        project_name: Optional project name for tracking.

    Raises:
        ValueError if the scorer function is invalid.

    Example:
        >>> def my_scorer(dataset_item: Dict[str, Any], task_outputs: Dict[str, Any]) -> score_result.ScoreResult:
        >>>     return score_result.ScoreResult(name="my_metric", value=1.0)
        >>>
        >>> wrapper = ScorerWrapperMetric(scorer_function=my_scorer, name="wrapped_scorer")
        >>> result = wrapper.score(dataset_item={"text": "hello"}, task_outputs={"text": "hello"})
    """

    def __init__(
        self,
        scorer: scorer_function.ScorerFunction,
        name: str,
        track: bool = True,
        project_name: Optional[str] = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        self.scorer = scorer

        # validate scorer function
        scorer_function.validate_scorer_function(scorer)

    def score(
        self,
        dataset_item: Dict[str, Any],
        task_outputs: Dict[str, Any],
        **kwargs: Any,
    ) -> Union[score_result.ScoreResult, List[score_result.ScoreResult]]:
        """
        Score using the wrapped ScorerFunction.

        The scorer receives only the arguments its signature declares, so it can take
        any subset of ``dataset_item``, ``task_outputs`` and (for task-span scorers)
        ``task_span``. A scorer that accepts ``**kwargs`` receives all of them.

        Args:
            dataset_item: The dataset item data to score against
            task_outputs: The output dictionary to be scored - can be the output of LLM task, etc.
            **kwargs: Additional keyword arguments (ignored by the scorer function)

        Returns:
            ScoreResult from the wrapped scorer function
        """
        return self._call_scorer(dataset_item=dataset_item, task_outputs=task_outputs)

    def _call_scorer(
        self, **arguments: Any
    ) -> Union[score_result.ScoreResult, List[score_result.ScoreResult]]:
        # Scorers receive a fixed set of arguments, unlike regular metrics.
        # Bind defaulted positional-only slots before later supplied values.
        # A truly missing required scorer argument is still a failed score,
        # not a missing dataset key that aborts evaluation.
        for name, parameter in inspect.signature(self.scorer).parameters.items():
            if parameter.kind != inspect.Parameter.POSITIONAL_ONLY:
                break
            if name in arguments:
                continue
            if parameter.default is inspect.Parameter.empty:
                raise TypeError(f"Scorer {self.name!r} is missing argument {name!r}")
            arguments[name] = parameter.default

        positional_arguments, keyword_arguments = (
            arguments_helpers.select_score_arguments(
                score_function=self.scorer,
                kwargs=arguments,
                score_name=self.name,
            )
        )
        return self.scorer(*positional_arguments, **keyword_arguments)


class ScorerWrapperMetricTaskSpan(ScorerWrapperMetric):
    def __init__(
        self,
        scorer: scorer_function.ScorerFunction,
        name: str,
        track: bool = True,
        project_name: Optional[str] = None,
    ) -> None:
        super().__init__(
            scorer=scorer, name=name, track=track, project_name=project_name
        )

    def score(
        self,
        dataset_item: Dict[str, Any],
        task_outputs: Dict[str, Any],
        task_span: Optional[models.SpanModel] = None,
        **kwargs: Any,
    ) -> Union[score_result.ScoreResult, List[score_result.ScoreResult]]:
        """
        Score using the wrapped ScorerFunction.

        The scorer receives only the arguments its signature declares; a scorer that
        declares ``task_span`` always gets it, as ``None`` when no span was collected.

        Args:
            dataset_item: The dataset item data to score against
            task_outputs: The output dictionary to be scored - can be the output of LLM task, etc.
            task_span: The collected task span data.
            **kwargs: Additional keyword arguments (ignored by the scorer function)

        Returns:
            ScoreResult from the wrapped scorer function
        """
        if scorer_function.has_task_span_in_parameters(self.scorer):
            # Pass task_span even when there is none, so a scorer that declares it
            # without a default gets None instead of failing with a TypeError.
            return self._call_scorer(
                dataset_item=dataset_item,
                task_outputs=task_outputs,
                task_span=task_span,
            )

        return self._call_scorer(dataset_item=dataset_item, task_outputs=task_outputs)


def _scorer_name(scorer: Callable) -> str:
    # functools.partial objects and callable class instances have no __name__.
    if isinstance(scorer, functools.partial):
        return _scorer_name(scorer.func)
    name = getattr(scorer, "__name__", None)
    return name if isinstance(name, str) and name else type(scorer).__name__


def wrap_scorer_functions(
    scorer_functions: List[scorer_function.ScorerFunction], project_name: Optional[str]
) -> List[base_metric.BaseMetric]:
    metrics: List[base_metric.BaseMetric] = []
    for f in scorer_functions:
        name = _scorer_name(f)
        if scorer_function.has_task_span_in_parameters(f):
            metrics.append(
                ScorerWrapperMetricTaskSpan(
                    scorer=f, project_name=project_name, name=name
                )
            )
        else:
            metrics.append(
                ScorerWrapperMetric(scorer=f, project_name=project_name, name=name)
            )

    return metrics
