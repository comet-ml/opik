# mypy: disable-error-code=no-untyped-def

import json
from typing import Any

import pytest

from opik_optimizer import ChatPrompt, EvolutionaryOptimizer
from opik_optimizer.core import llm_calls
from tests.unit.test_helpers import (
    STANDARD_DATASET_ITEMS,
    make_mock_dataset,
    make_simple_metric,
)

SYSTEM_MESSAGE = (
    "Read https://example.com/help.html first. "
    "Charge a 2.5% fee. "
    'Reply with JSON like {"confidence": 0.95}. '
    "Be brief."
)
BROKEN_TEXT = ["example. com", "help. html", "2. 5%", "0. 95"]


@pytest.mark.parametrize(
    "mutation_rate,crossover_rate",
    [(0.0, 1.0), (1.0, 0.0)],
    ids=["crossover", "mutation"],
)
def test_optimize_prompt__periods_inside_words__words_are_not_split(
    mock_full_optimization_flow,
    monkeypatch: pytest.MonkeyPatch,
    mutation_rate: float,
    crossover_rate: float,
) -> None:
    mock_full_optimization_flow()
    messages = [
        {"role": "system", "content": SYSTEM_MESSAGE},
        {"role": "user", "content": "{question}"},
    ]

    def fake_call_model(*, response_model: Any = None, **_kwargs: Any) -> Any:
        if response_model is not None:
            return response_model.model_validate(messages)
        return json.dumps([messages])

    scored_system_messages: list[str] = []

    def fake_evaluate_prompt(*, prompt: dict[str, ChatPrompt], **_kwargs: Any) -> float:
        [chat_prompt] = prompt.values()
        scored_system_messages.append(chat_prompt.get_messages()[0]["content"])
        return 0.5

    monkeypatch.setattr(llm_calls, "call_model", fake_call_model)
    optimizer = EvolutionaryOptimizer(
        model="gpt-4o-mini",
        verbose=0,
        seed=42,
        mutation_rate=mutation_rate,
        crossover_rate=crossover_rate,
        adaptive_mutation=False,
        enable_llm_crossover=False,
    )
    monkeypatch.setattr(optimizer, "evaluate_prompt", fake_evaluate_prompt)

    optimizer.optimize_prompt(
        prompt=ChatPrompt(system=SYSTEM_MESSAGE, user="{question}"),
        dataset=make_mock_dataset(
            STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
        ),
        metric=make_simple_metric(),
        max_trials=60,
    )

    broken = [
        text
        for text in scored_system_messages
        if any(fragment in text for fragment in BROKEN_TEXT)
    ]
    assert len(scored_system_messages) > 1
    assert broken == []
