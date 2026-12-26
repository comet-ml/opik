# mypy: disable-error-code=no-untyped-def

import itertools
import json
from typing import Any

import pytest

from opik_optimizer import ChatPrompt, EvolutionaryOptimizer
from opik_optimizer.algorithms.evolutionary_optimizer.ops import crossover_ops
from opik_optimizer.core import llm_calls
from tests.unit.test_helpers import (
    STANDARD_DATASET_ITEMS,
    make_mock_dataset,
    make_simple_metric,
)

POPULATION_SIZE = 4
BEST_SYSTEM_MESSAGE = "best prompt"


@pytest.mark.parametrize("enable_moo", [True, False])
@pytest.mark.parametrize("best_score", [0.9, 1.0])
def test_optimize_prompt__restart_population_has_best_prompt__best_prompt_returned(
    mock_full_optimization_flow,
    monkeypatch: pytest.MonkeyPatch,
    enable_moo: bool,
    best_score: float,
) -> None:
    mock_full_optimization_flow()
    prompt_numbers = itertools.count()
    population_numbers = itertools.count()

    def make_messages(system_message: str | None = None) -> list[dict[str, str]]:
        return [
            {
                "role": "system",
                "content": system_message or f"prompt {next(prompt_numbers)}",
            },
            {"role": "user", "content": "{question}"},
        ]

    def fake_call_model(*, response_model: Any = None, **_kwargs: Any) -> Any:
        if response_model is crossover_ops.CrossoverResponse:
            return response_model.model_validate(
                {"child_1": make_messages(), "child_2": make_messages()}
            )
        # Each population takes one call for fresh starts and one for variations.
        # Scores never change before the restart, so it builds the second one.
        call_number = next(population_numbers)
        if call_number % 2 == 0:
            return json.dumps([make_messages()])
        system_message = BEST_SYSTEM_MESSAGE if call_number == 3 else None
        return json.dumps(
            {
                "prompts": [
                    {"prompt": make_messages(system_message)},
                    {"prompt": make_messages()},
                ]
            }
        )

    scored_system_messages: list[str] = []

    def fake_evaluate_prompt(*, prompt: dict[str, ChatPrompt], **_kwargs: Any) -> float:
        [chat_prompt] = prompt.values()
        system_message = chat_prompt.get_messages()[0]["content"]
        scored_system_messages.append(system_message)
        return best_score if system_message == BEST_SYSTEM_MESSAGE else 0.5

    monkeypatch.setattr(llm_calls, "call_model", fake_call_model)
    optimizer = EvolutionaryOptimizer(
        model="gpt-4o-mini",
        verbose=0,
        seed=42,
        population_size=POPULATION_SIZE,
        elitism_size=1,
        mutation_rate=0.0,
        adaptive_mutation=False,
        crossover_rate=1.0,
        enable_moo=enable_moo,
    )
    monkeypatch.setattr(optimizer, "evaluate_prompt", fake_evaluate_prompt)

    result = optimizer.optimize_prompt(
        prompt=ChatPrompt(system="Test", user="{question}"),
        dataset=make_mock_dataset(
            STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
        ),
        metric=make_simple_metric(),
        max_trials=1000,
    )

    assert BEST_SYSTEM_MESSAGE in scored_system_messages
    assert result.score == best_score
    assert isinstance(result.prompt, ChatPrompt)
    assert result.prompt.get_messages()[0]["content"] == BEST_SYSTEM_MESSAGE
