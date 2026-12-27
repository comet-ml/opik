# mypy: disable-error-code=no-untyped-def

import itertools
import json
from typing import Any

import pytest

from opik_optimizer import ChatPrompt, EvolutionaryOptimizer
from opik_optimizer.algorithms.evolutionary_optimizer.ops import (
    crossover_ops,
    population_ops,
)
from opik_optimizer.core import llm_calls
from tests.unit.test_helpers import (
    STANDARD_DATASET_ITEMS,
    make_mock_dataset,
    make_simple_metric,
)


@pytest.mark.parametrize(
    ("previous_best", "current_best", "expected_count"),
    [
        (0.5, 0.6, 0),
        (0.5, 0.501, 3),
        (0.5, 0.5, 3),
        (0.0, 0.001, 0),
        (0.0, 0.0, 3),
        (0.0, -0.1, 3),
        (-0.5, -0.4, 0),
        (-0.5, -0.499, 3),
        (-0.5, -0.5, 3),
        (-0.5, -0.6, 3),
        (-1.0, -1.005, 3),
    ],
)
def test_should_restart_population__counts_generations_without_improvement(
    previous_best: float, current_best: float, expected_count: int
) -> None:
    should_restart, count, history = population_ops.should_restart_population(
        curr_best=current_best,
        best_primary_score_history=[previous_best],
        gens_since_pop_improvement=2,
        default_restart_threshold=0.01,
        default_restart_generations=3,
    )

    assert count == expected_count
    assert should_restart is (expected_count == 3)
    assert history == [previous_best, current_best]


def test_optimize_prompt__optimizer_used_again__restart_counters_start_over(
    mock_full_optimization_flow,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    mock_full_optimization_flow()
    prompt_numbers = itertools.count()

    def make_messages() -> list[dict[str, str]]:
        return [
            {"role": "system", "content": f"prompt {next(prompt_numbers)}"},
            {"role": "user", "content": "{question}"},
        ]

    def fake_call_model(*, response_model: Any = None, **_kwargs: Any) -> Any:
        if response_model is crossover_ops.CrossoverResponse:
            return response_model.model_validate(
                {"child_1": make_messages(), "child_2": make_messages()}
            )
        return json.dumps({"prompts": [{"prompt": make_messages()}]})

    monkeypatch.setattr(llm_calls, "call_model", fake_call_model)
    optimizer = EvolutionaryOptimizer(
        model="gpt-4o-mini",
        verbose=0,
        seed=42,
        population_size=4,
        elitism_size=1,
        mutation_rate=0.0,
        adaptive_mutation=False,
        crossover_rate=1.0,
    )
    monkeypatch.setattr(optimizer, "evaluate_prompt", lambda **_kwargs: 0.5)

    restart_rounds: list[int] = []
    restart_population = population_ops.restart_population

    def spy_restart_population(*args: Any, **kwargs: Any) -> list[Any]:
        restart_rounds.append(optimizer._current_round)
        return restart_population(*args, **kwargs)

    monkeypatch.setattr(population_ops, "restart_population", spy_restart_population)

    def run() -> list[int]:
        restart_rounds.clear()
        optimizer.optimize_prompt(
            prompt=ChatPrompt(system="Test", user="{question}"),
            dataset=make_mock_dataset(
                STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
            ),
            metric=make_simple_metric(),
            max_trials=1000,
        )
        return list(restart_rounds)

    first_run = run()

    assert first_run == [optimizer.DEFAULT_RESTART_GENERATIONS]
    assert run() == first_run
