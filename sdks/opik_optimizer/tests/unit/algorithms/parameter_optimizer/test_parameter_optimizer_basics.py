# mypy: disable-error-code=no-untyped-def

from __future__ import annotations

import copy
from collections.abc import Callable
from typing import Any
from unittest.mock import MagicMock

import pytest

from opik_optimizer import ChatPrompt, ParameterOptimizer
from opik_optimizer.utils import tool_helpers
from tests.unit.algorithms.parameter_optimizer._test_builders import float_param, space
from tests.unit.fixtures import assert_baseline_early_stop, make_baseline_prompt
from tests.unit.test_helpers import (
    make_mock_dataset,
    make_simple_metric,
    STANDARD_DATASET_ITEMS,
)


class TestParameterOptimizerInit:
    @pytest.mark.parametrize(
        "kwargs,expected",
        [
            ({"model": "gpt-4o"}, {"model": "gpt-4o", "seed": 42}),
            (
                {"model": "gpt-4o-mini", "verbose": 0, "seed": 123},
                {"model": "gpt-4o-mini", "verbose": 0, "seed": 123},
            ),
        ],
    )
    def test_initialization(
        self, kwargs: dict[str, Any], expected: dict[str, Any]
    ) -> None:
        optimizer = ParameterOptimizer(**kwargs)
        for key, value in expected.items():
            assert getattr(optimizer, key) == value


class TestParameterOptimizerEarlyStop:
    def test_skips_on_perfect_score(
        self,
        mock_opik_client: Callable[..., MagicMock],
        monkeypatch: pytest.MonkeyPatch,
    ) -> None:
        mock_opik_client()
        dataset = make_mock_dataset(
            STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
        )
        optimizer = ParameterOptimizer(model="gpt-4o", perfect_score=0.95)

        monkeypatch.setattr(optimizer, "evaluate_prompt", lambda **kwargs: 0.96)
        monkeypatch.setattr(
            "optuna.create_study",
            lambda **kwargs: (_ for _ in ()).throw(AssertionError("should not run")),
        )

        prompt = make_baseline_prompt()
        parameter_space = space(float_param("temperature"))
        result = optimizer.optimize_parameter(
            prompt=prompt,
            dataset=dataset,
            metric=make_simple_metric(),
            parameter_space=parameter_space,
            max_trials=1,
        )

        assert_baseline_early_stop(result, perfect_score=0.95)
        assert result.details["n_trials"] == 0
        # ParameterOptimizer bypasses runtime.build_final_result, so it must surface
        # scoring_health in its own result details (present, not dropped) — here the
        # float-mode baseline leaves it unset, so it falls back to the all-clear shape.
        assert result.details["scoring_health"] == {"failed_count": 0, "total_count": 0}


class TestPromptSettings:
    def _optimize(
        self,
        monkeypatch: pytest.MonkeyPatch,
        *,
        prompt: ChatPrompt | dict[str, ChatPrompt],
        parameter: Any,
        **optimizer_kwargs: Any,
    ) -> tuple[Any, list[dict[str, dict[str, Any]]], list[dict[str, Any]]]:
        # Returns the result, and each trial's settings and experiment config.
        optimizer = ParameterOptimizer(model="gpt-4o", verbose=0, **optimizer_kwargs)
        scored: list[dict[str, dict[str, Any]]] = []
        configs: list[dict[str, Any]] = []

        def score_and_record(**kwargs: Any) -> float:
            scored.append(
                {
                    name: copy.deepcopy(scored_prompt.model_kwargs)
                    for name, scored_prompt in kwargs["prompt"].items()
                }
            )
            configs.append(kwargs["experiment_config"])
            return len(scored) / 10  # Every trial beats the one before it.

        def attributes_match_config(_study: Any, trial: Any) -> None:
            first_prompt_kwargs = next(iter(trial.user_attrs["model_kwargs"].values()))
            metadata = configs[-1]["optimizer_metadata"]
            assert first_prompt_kwargs == metadata["model_parameters"]

        monkeypatch.setattr(optimizer, "evaluate_prompt", score_and_record)
        result = optimizer.optimize_parameter(
            prompt=prompt,
            dataset=make_mock_dataset(
                STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
            ),
            metric=make_simple_metric(),
            parameter_space=space(parameter),
            max_trials=4,
            callbacks=[attributes_match_config],
        )
        _baseline, *trials = scored
        assert len(trials) == 4
        return result, trials, configs[1:]

    def test_trials_and_result_keep_each_prompts_own_settings(
        self,
        mock_opik_client: Callable[..., MagicMock],
        monkeypatch: pytest.MonkeyPatch,
    ) -> None:
        mock_opik_client()
        settings: dict[str, dict[str, Any]] = {
            "judge": {
                "response_format": {"type": "json_object"},
                "top_p": 0.3,
                "reasoning_effort": "low",
            },
            "writer": {"max_tokens": 900},
        }
        prompts = {
            name: ChatPrompt(
                name=name, system=name, model_parameters=copy.deepcopy(own)
            )
            for name, own in settings.items()
        }

        defaults = {
            "top_p": 0.9,
            "timeout": 30,
            "stop": ["END"],
            "reasoning_effort": "high",
        }
        result, trials, configs = self._optimize(
            monkeypatch,
            prompt=prompts,
            parameter=float_param("temperature"),
            model_parameters=defaults,
        )

        # The experiment config covers the first prompt. It shows the prompt's own top_p
        # and no longer the default reasoning_effort, which the trial didn't use.
        assert [c["optimizer_metadata"]["model_parameters"] for c in configs] == [
            {
                "top_p": 0.3,
                "timeout": 30,
                "stop": ["END"],
                "reasoning_effort": None,
                "temperature": trial["judge"]["temperature"],
            }
            for trial in trials
        ]
        # The optimizer's own settings are defaults, so the prompt's settings win.
        expected = {name: {**defaults, **own} for name, own in settings.items()}
        returned = {name: p.model_kwargs for name, p in result.prompt.items()}
        assert result.get_optimized_model_kwargs() == returned
        for tuned in [*trials, returned]:
            for name, model_kwargs in tuned.items():
                assert 0.0 <= model_kwargs.pop("temperature") <= 1.0
            assert tuned == expected
        assert {name: p.model_kwargs for name, p in prompts.items()} == settings

    def test_tuned_value_replaces_only_the_searched_setting(
        self,
        mock_opik_client: Callable[..., MagicMock],
        monkeypatch: pytest.MonkeyPatch,
    ) -> None:
        mock_opik_client()
        prompt = ChatPrompt(
            name="p",
            system="Test",
            model_parameters={
                "sampling": {"top_p": 5.0, "top_k": 40, "min_p": 0.1},
                "timeout": 10,
            },
        )

        result, trials, configs = self._optimize(
            monkeypatch,
            prompt=prompt,
            parameter=float_param("top_p", target="sampling.top_p"),
            model_parameters={"sampling": {"top_k": 5}, "timeout": 30},
        )

        for model_kwargs in [
            *(trial["p"] for trial in trials),
            result.prompt.model_kwargs,
        ]:
            assert set(model_kwargs) == {"sampling", "timeout"}
            assert model_kwargs["timeout"] == 10
            assert 0.0 <= model_kwargs["sampling"]["top_p"] <= 1.0
            assert model_kwargs["sampling"]["top_k"] == 40
            assert model_kwargs["sampling"]["min_p"] == 0.1
        # The config shows the prompt's top_k, not the default, and leaves out its min_p.
        assert [c["optimizer_metadata"]["model_parameters"] for c in configs] == [
            {
                "timeout": 10,
                "sampling": {"top_k": 40, "top_p": trial["p"]["sampling"]["top_p"]},
            }
            for trial in trials
        ]
        assert result.initial_prompt.model_kwargs == prompt.model_kwargs

    def test_experiment_config_does_not_show_unused_nested_defaults(
        self,
        mock_opik_client: Callable[..., MagicMock],
        monkeypatch: pytest.MonkeyPatch,
    ) -> None:
        mock_opik_client()
        defaults = {
            "extra_body": {
                "reasoning": {"enabled": True, "effort": "high", "summary": "auto"}
            }
        }
        own = {"extra_body": {"reasoning": {"enabled": False, "effort": "low"}}}

        _, trials, configs = self._optimize(
            monkeypatch,
            prompt=ChatPrompt(name="p", system="Test", model_parameters=own),
            parameter=float_param("budget", target="extra_body.reasoning.budget"),
            model_parameters=defaults,
        )

        for trial, config in zip(trials, configs):
            used = trial["p"]["extra_body"]["reasoning"]
            # evaluate_prompt merges the config over the optimizer's defaults.
            saved = tool_helpers.deep_merge_dicts(
                defaults, config["optimizer_metadata"]["model_parameters"]
            )
            assert used["enabled"] is False
            assert saved["extra_body"]["reasoning"] == {
                "enabled": False,
                "effort": None,
                "summary": None,
                "budget": used["budget"],
            }
