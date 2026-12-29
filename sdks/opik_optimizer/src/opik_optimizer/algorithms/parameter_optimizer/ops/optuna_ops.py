"""Shared Optuna operations for the parameter optimizer."""

from __future__ import annotations

from collections.abc import Callable
from datetime import datetime, timezone
from typing import Any, TYPE_CHECKING
import copy
import logging

import optuna
from optuna import importance as optuna_importance
from optuna.trial import Trial, TrialState

from opik import Dataset

from ....api_objects import chat_prompt
from ....api_objects.types import MetricFunction
from ....agents import OptimizableAgent
from ....core import runtime
from ....core.state import OptimizationContext
from ....utils import display as display_utils
from ....utils.logging import debug_log, _sanitize_debug_value
from ....utils.scoring import improves_over
from .search_ops import ParameterSearchSpace
from .sensitivity_ops import sensitivity_analysis
from .. import reporting

if TYPE_CHECKING:  # pragma: no cover - typing only
    from ..parameter_optimizer import ParameterOptimizer

logger = logging.getLogger(__name__)


def _as_dict(value: Any) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def copy_model_kwargs(
    prompts: dict[str, chat_prompt.ChatPrompt],
) -> dict[str, dict[str, Any]]:
    return {
        name: copy.deepcopy(prompt.model_kwargs or {})
        for name, prompt in prompts.items()
    }


def _settings_to_record(
    used: dict[str, Any], defaults: dict[str, Any]
) -> dict[str, Any]:
    # Settings that only the prompt has are left out: they were not in the experiment config before.
    # An overriding value that isn't a number shows as None, as it may be private. Every default
    # keeps its key, or prepare_experiment_config would merge the unused default back in.
    recorded: dict[str, Any] = {}
    for key, default in defaults.items():
        value = used.get(key)
        if value == default or isinstance(value, (int, float)):
            recorded[key] = value
        elif isinstance(default, dict):
            recorded[key] = _settings_to_record(_as_dict(value), default)
        else:
            recorded[key] = None
    return recorded


def build_optuna_objective(
    *,
    optimizer: ParameterOptimizer,
    context: OptimizationContext,
    current_space_ref: dict[str, ParameterSearchSpace],
    stage_ref: dict[str, Any],
    stage_counts: dict[str, int],
    best_state: dict[str, Any],
    base_prompts: dict[str, chat_prompt.ChatPrompt],
    base_model_kwargs: dict[str, Any],
    evaluation_dataset: Dataset,
    metric: MetricFunction,
    agent: OptimizableAgent | None,
    experiment_config: dict[str, Any] | None,
    n_samples: int | float | str | None,
    n_samples_strategy: str | None,
    total_trials: int,
) -> Callable[[Trial], float]:
    """
    Build an Optuna objective function for parameter optimization.

    This function creates a callable that Optuna will use to evaluate trial configurations.
    For each trial, it samples parameter values from the search space, applies them to the
    base prompts, evaluates the resulting prompts using the provided metric, and tracks
    the best state.

    Args:
        optimizer: The ParameterOptimizer instance managing the optimization.
        context: The OptimizationContext containing optimization state and configuration.
        current_space_ref: Dictionary containing the ParameterSearchSpace to sample from.
        stage_ref: Dictionary containing stage metadata (name, type, search scales, etc.).
        stage_counts: Dictionary tracking trial counts per stage (mutated during execution).
        best_state: Dictionary tracking the best score and prompts found (mutated during execution).
        base_prompts: Base prompts to apply parameter variations to. Settings that are
            not in the search space keep the values they have here.
        base_model_kwargs: The optimizer's own model settings, recorded with each trial.
        evaluation_dataset: Dataset to evaluate prompts against.
        metric: Metric function to score prompt performance.
        agent: Optional agent to use for evaluation.
        experiment_config: Optional experiment configuration overrides.
        n_samples: Number of samples per evaluation (for pass@k evaluation).
        n_samples_strategy: Strategy for selecting samples.
        total_trials: Total number of trials in this optimization phase.

    Returns:
        A callable that takes an Optuna Trial and returns a float score. The objective
        function samples parameters, evaluates prompts, updates best_state, records trial
        data, and returns the evaluation score.
    """

    prompts_to_record = {name: prompt.copy() for name, prompt in base_prompts.items()}
    for prompt in prompts_to_record.values():
        prompt.model_kwargs = _settings_to_record(
            prompt.model_kwargs or {}, base_model_kwargs
        )

    def objective(trial: Trial) -> float:
        sampled_values = current_space_ref["space"].suggest(trial)

        tuned_prompts = current_space_ref["space"].apply_to_prompts(
            base_prompts, sampled_values
        )
        recorded_prompts = current_space_ref["space"].apply_to_prompts(
            prompts_to_record, sampled_values
        )

        with reporting.display_trial_evaluation(
            trial_number=trial.number,
            total_trials=total_trials,
            stage=stage_ref["name"],
            parameters=sampled_values,
            verbose=optimizer.verbose,
            selection_summary=display_utils.summarize_selection_policy(tuned_prompts),
        ) as trial_reporter:
            optimizer._set_reporter(trial_reporter)
            debug_log(
                "trial_start",
                trial_index=trial.number + 1,
                trials_completed=context.trials_completed,
                max_trials=total_trials,
            )
            stage = stage_ref["name"]
            stage_counts[stage] = stage_counts.get(stage, 0) + 1
            round_handle = optimizer.pre_round(
                context,
                stage=stage,
                type=stage_ref.get("type"),
                stage_count=stage_counts[stage],
                local_search_scale=stage_ref.get("local_search_scale"),
                local_trials=stage_ref.get("local_trials"),
                global_trials=stage_ref.get("global_trials"),
            )
            optimizer.pre_trial(context, tuned_prompts, round_handle=round_handle)
            sampling_tag = optimizer._build_sampling_tag(
                scope="parameter_trial",
                candidate_id=str(trial.number),
            )
            # Override optimizer_metadata.model_parameters with the recorded settings of this trial
            # (the optimizer's own and the sampled ones); the first prompt's if several.
            first_prompt = next(iter(recorded_prompts.values()))
            trial_model_kwargs = copy.deepcopy(first_prompt.model_kwargs or {})
            # Create experiment_config override with trial-specific model_parameters
            trial_experiment_config = (
                copy.deepcopy(experiment_config) if experiment_config else {}
            )
            if "optimizer_metadata" not in trial_experiment_config:
                trial_experiment_config["optimizer_metadata"] = {}
            trial_experiment_config["optimizer_metadata"]["model_parameters"] = (
                trial_model_kwargs
            )
            score = optimizer.evaluate_prompt(
                prompt=tuned_prompts,
                agent=agent,
                dataset=evaluation_dataset,
                metric=metric,
                n_threads=optimizer.n_threads,
                verbose=optimizer.verbose,
                experiment_config=trial_experiment_config,
                n_samples=n_samples,
                n_samples_strategy=n_samples_strategy or context.n_samples_strategy,
                sampling_tag=sampling_tag,
            )

            prev_best_score = best_state["score"]
            if score > best_state["score"]:
                best_state["score"] = score
                best_state["prompts"] = copy.deepcopy(tuned_prompts)

            trial_reporter.set_score(score, prev_best_score)
            optimizer._clear_reporter()
            debug_log(
                "trial_end",
                trial_index=trial.number + 1,
                score=score,
                trials_completed=context.trials_completed,
            )

        trial.set_user_attr("parameters", sampled_values)
        raw_model_kwargs = copy_model_kwargs(recorded_prompts)
        model_kwargs_for_trial = {}
        for name, kwargs in raw_model_kwargs.items():
            sanitized = _sanitize_debug_value(kwargs)
            model_kwargs_for_trial[name] = _as_dict(sanitized)
        trial.set_user_attr("model_kwargs", model_kwargs_for_trial)
        trial.set_user_attr(
            "model", {name: p.model for name, p in tuned_prompts.items()}
        )
        trial.set_user_attr("stage", stage)
        if stage_ref.get("type") is not None:
            trial.set_user_attr("type", stage_ref.get("type"))
        if stage_ref.get("local_search_scale") is not None:
            trial.set_user_attr(
                "local_search_scale", stage_ref.get("local_search_scale")
            )
        if stage_ref.get("local_trials") is not None:
            trial.set_user_attr("local_trials", stage_ref.get("local_trials"))
        if stage_ref.get("global_trials") is not None:
            trial.set_user_attr("global_trials", stage_ref.get("global_trials"))

        parameters_for_history = _as_dict(_sanitize_debug_value(sampled_values))
        runtime.record_and_post_trial(
            optimizer=optimizer,
            context=context,
            prompt_or_payload=tuned_prompts,
            score=score,
            candidate_id=f"trial{trial.number}",
            extra={
                "parameters": parameters_for_history,
                "model": trial.user_attrs.get("model"),
                "stage": stage,
                "type": stage_ref.get("type"),
            },
            round_handle=round_handle,
            timestamp=datetime.now(timezone.utc).isoformat(),
            post_extras={
                "parameters": parameters_for_history,
                "model": trial.user_attrs.get("model"),
                "stage": stage,
                "type": stage_ref.get("type"),
            },
        )
        optimizer.post_round(
            round_handle=round_handle,
            context=context,
            stop_reason=context.finish_reason,
        )
        return float(score)

    return objective


def run_optuna_phase(
    *,
    optimizer: ParameterOptimizer,
    study: optuna.study.Study,
    objective: Callable[[Trial], float],
    n_trials: int,
    timeout: float | None,
    callbacks: list[Callable[[optuna.study.Study, optuna.trial.FrozenTrial], None]]
    | None,
    stage_name: str,
    space: ParameterSearchSpace,
    stage_ref: dict[str, Any],
    current_space_ref: dict[str, ParameterSearchSpace],
    stage_records: list[dict[str, Any]],
    search_ranges: dict[str, dict[str, Any]],
    scale: float | None = None,
    local_trials: int | None = None,
    global_trials: int | None = None,
    display_title: str | None = None,
    display_description: str | None = None,
) -> None:
    if n_trials <= 0:
        return
    stage_ref["name"] = stage_name
    stage_ref["type"] = stage_name
    stage_ref["local_search_scale"] = scale
    stage_ref["local_trials"] = local_trials
    stage_ref["global_trials"] = global_trials
    current_space_ref["space"] = space
    stage_range = space.describe()
    stage_records.append(
        {
            "stage": stage_name,
            "trials": n_trials,
            "scale": scale if scale is not None else 1.0,
            "parameters": stage_range,
        }
    )
    search_ranges[stage_name] = stage_range

    if optimizer.verbose >= 1 and display_title:
        from rich.text import Text
        from rich.console import Console

        console = Console()
        console.print("")
        console.print(Text(display_title, style="bold cyan"))
        if display_description:
            console.print(Text(display_description))
        console.print("")

    study.optimize(
        objective,
        n_trials=n_trials,
        timeout=timeout,
        callbacks=callbacks,
        show_progress_bar=False,
    )


def completed_trials(study: optuna.study.Study) -> list[optuna.trial.FrozenTrial]:
    return [
        trial
        for trial in study.trials
        if trial.state == TrialState.COMPLETE and trial.value is not None
    ]


def select_best_trial(
    *,
    completed_trials: list[optuna.trial.FrozenTrial],
    best_score: float,
    best_parameters: dict[str, Any],
    best_model_kwargs: dict[str, Any],
    best_model: dict[str, str],
) -> tuple[float, dict[str, Any], dict[str, Any], dict[str, str]]:
    if not completed_trials:
        return best_score, best_parameters, best_model_kwargs, best_model
    best_trial = max(completed_trials, key=lambda t: t.value)  # type: ignore[arg-type]
    if best_trial.value is not None:
        best_value = float(best_trial.value)
        # OPIK-7038: strict tie policy. Only adopt a trial that STRICTLY beats
        # the incumbent (routed through the shared ``improves_over`` helper). A
        # tie keeps the incumbent — on the first call that incumbent is the
        # baseline (empty ``best_parameters`` + baseline model kwargs), so a
        # tied trial no longer leaks its parameters into the returned payload
        # while the ``reused_baseline`` flag still reports "kept the original".
        if improves_over(best_value, best_score):
            best_score = best_value
            best_parameters = best_trial.user_attrs.get("parameters", {})
            best_model_kwargs = best_trial.user_attrs.get("model_kwargs", {})
            best_model = best_trial.user_attrs.get("model", best_model)
    return best_score, best_parameters, best_model_kwargs, best_model


def compute_parameter_importance(
    *,
    study: optuna.study.Study,
    completed_trials: list[optuna.trial.FrozenTrial],
    expanded_parameter_space: ParameterSearchSpace,
) -> dict[str, float]:
    try:
        importance = optuna_importance.get_param_importances(study)
    except (ValueError, RuntimeError, ImportError):
        importance = {}

    if not importance or all(value == 0 for value in importance.values()):
        return sensitivity_analysis(
            completed_trials, expanded_parameter_space.parameters
        )
    return importance
