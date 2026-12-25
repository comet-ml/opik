"""EvolutionaryOptimizer must only change the roles selected by `optimize_prompts`."""

from __future__ import annotations

import copy
import itertools
import json
import logging
from collections.abc import Callable
from typing import Any

import pytest

from opik_optimizer import ChatPrompt, EvolutionaryOptimizer
from opik_optimizer.algorithms.evolutionary_optimizer.ops import tool_ops
from opik_optimizer.algorithms.evolutionary_optimizer.types import (
    CrossoverResponse,
    MutationResponse,
)
from tests.unit.fixtures import system_message, user_message
from tests.unit.test_helpers import (
    STANDARD_DATASET_ITEMS,
    make_mock_dataset,
    make_simple_metric,
)

# Sentence crossover splits on every ".", so it changes "v1.5" even when both parents
# have the same text.
SYSTEM = "Answer for API v1.5 only"
USER = "Question about API v1.5: {question}"
ORIGINAL = {"system": SYSTEM, "user": USER}

TOOL = {
    "type": "function",
    "function": {
        "name": "search",
        "description": "Search.",
        "parameters": {"type": "object", "properties": {}},
    },
}

Candidate = dict[str, ChatPrompt]
RunOptimizer = Callable[..., tuple[Candidate, list[Candidate]]]


@pytest.fixture
def run_optimizer(
    monkeypatch: pytest.MonkeyPatch, mock_full_optimization_flow: Callable[..., Any]
) -> RunOptimizer:
    """Run `optimize_prompt` with an LLM that rewrites every message it is given.

    Returns the best candidate and every candidate that was scored. By default each
    candidate scores higher than the previous one, so the last one wins.
    """

    def _run(
        prompt: ChatPrompt | Candidate,
        *,
        improve: bool = True,
        optimizer_params: dict[str, Any] | None = None,
        **optimize_kwargs: Any,
    ) -> tuple[Candidate, list[Candidate]]:
        mock_full_optimization_flow(evaluation_score=0.1)
        counter = itertools.count(1)

        def rewritten() -> list[dict[str, Any]]:
            index = next(counter)
            return [
                system_message(f"System {index}. Rewritten {index}."),
                user_message(f"User {index}. Rewritten {index}."),
            ]

        def fake_call_model(**kwargs: Any) -> Any:
            response_model = kwargs.get("response_model")
            if response_model is CrossoverResponse:
                return CrossoverResponse.model_validate(
                    {"child_1": rewritten(), "child_2": rewritten()}
                )
            if response_model is MutationResponse:
                return MutationResponse.model_validate(rewritten())
            request = kwargs["messages"][-1]["content"]
            if request.startswith("Initial prompt:"):
                variations = [{"prompt": rewritten()} for _ in range(4)]
                return json.dumps({"prompts": variations})
            return json.dumps([rewritten()])

        monkeypatch.setattr("opik_optimizer.core.llm_calls.call_model", fake_call_model)

        scored: list[Candidate] = []

        def fake_evaluate(
            _self: Any, context: Any, prompts: Candidate, **_kwargs: Any
        ) -> float:
            scored.append(prompts)
            context.trials_completed += 1
            return 0.2 + 0.001 * len(scored) if improve else 0.2

        monkeypatch.setattr(EvolutionaryOptimizer, "evaluate", fake_evaluate)

        optimizer = EvolutionaryOptimizer(
            model="gpt-4o-mini",
            verbose=0,
            seed=42,
            population_size=6,
            crossover_rate=1.0,
            **{"num_generations": 2, "mutation_rate": 0.0, **(optimizer_params or {})},
        )
        result = optimizer.optimize_prompt(
            prompt=prompt,
            dataset=make_mock_dataset(
                STANDARD_DATASET_ITEMS, name="test-dataset", dataset_id="dataset-123"
            ),
            metric=make_simple_metric(),
            max_trials=100,
            **optimize_kwargs,
        )
        best = result.prompt
        return best if isinstance(best, dict) else {best.name: best}, scored

    return _run


def _contents(candidates: list[Candidate], role: str) -> set[str]:
    return {
        message["content"]
        for candidate in candidates
        for prompt in candidate.values()
        for message in prompt.get_messages()
        if message["role"] == role
    }


@pytest.mark.parametrize("enable_moo", [True, False])
@pytest.mark.parametrize("enable_llm_crossover", [True, False])
@pytest.mark.parametrize(
    "optimize_kwargs, allowed_role, fixed_role",
    [
        ({}, "system", "user"),
        ({"optimize_prompts": "user"}, "user", "system"),
    ],
)
def test_optimize_prompt__role_not_allowed__message_never_changes(
    run_optimizer: RunOptimizer,
    enable_moo: bool,
    enable_llm_crossover: bool,
    optimize_kwargs: dict[str, Any],
    allowed_role: str,
    fixed_role: str,
) -> None:
    best, scored = run_optimizer(
        ChatPrompt(system=SYSTEM, user=USER),
        optimizer_params={
            "enable_moo": enable_moo,
            "enable_llm_crossover": enable_llm_crossover,
        },
        **optimize_kwargs,
    )

    assert _contents(scored, fixed_role) == {ORIGINAL[fixed_role]}
    assert len(_contents(scored, allowed_role)) > 6
    assert _contents([best], fixed_role) == {ORIGINAL[fixed_role]}
    assert _contents([best], allowed_role) != {ORIGINAL[allowed_role]}


def test_optimize_prompt__population_restart__fixed_message_never_changes(
    run_optimizer: RunOptimizer, monkeypatch: pytest.MonkeyPatch
) -> None:
    from opik_optimizer.algorithms.evolutionary_optimizer.ops import population_ops

    restarts: list[int] = []
    restart_population = population_ops.restart_population

    def spy(**kwargs: Any) -> list[Any]:
        restarts.append(1)
        return restart_population(**kwargs)

    monkeypatch.setattr(population_ops, "restart_population", spy)

    _, scored = run_optimizer(
        ChatPrompt(system=SYSTEM, user=USER),
        improve=False,
        optimizer_params={"num_generations": 6},
    )

    assert restarts
    assert _contents(scored, "user") == {USER}


def test_optimize_prompt__several_prompts__fixed_messages_stay_with_their_prompt(
    run_optimizer: RunOptimizer,
) -> None:
    prompts = {
        "first": ChatPrompt(name="first", system=SYSTEM, user="First: {question}"),
        "second": ChatPrompt(name="second", system=SYSTEM, user="Second: {question}"),
    }

    best, scored = run_optimizer(prompts)

    for name, prompt in prompts.items():
        candidates = [{name: candidate[name]} for candidate in [*scored, best]]
        assert _contents(candidates, "user") == {prompt.user}
        assert len(_contents(candidates, "system")) > 6


@pytest.mark.parametrize("enable_moo", [True, False])
@pytest.mark.parametrize("enable_llm_crossover", [True, False])
def test_optimize_prompt__only_tools_optimized__text_fixed_and_best_tools_returned(
    run_optimizer: RunOptimizer,
    monkeypatch: pytest.MonkeyPatch,
    enable_moo: bool,
    enable_llm_crossover: bool,
) -> None:
    counter = itertools.count(1)

    def fake_tool_candidates(
        *, current_prompt: ChatPrompt, **_kwargs: Any
    ) -> list[ChatPrompt]:
        candidate = current_prompt.copy()
        candidate.tools = copy.deepcopy(candidate.tools)
        assert candidate.tools is not None
        candidate.tools[0]["function"]["description"] = f"Search {next(counter)}."
        return [candidate]

    monkeypatch.setattr(
        tool_ops.toolcalling_utils,
        "generate_tool_description_candidates",
        fake_tool_candidates,
    )

    best, scored = run_optimizer(
        ChatPrompt(system=SYSTEM, user=USER, tools=[TOOL]),
        optimizer_params={
            "enable_moo": enable_moo,
            "enable_llm_crossover": enable_llm_crossover,
        },
        optimize_prompts=False,
        optimize_tools=True,
    )

    def description(candidate: Candidate) -> str:
        (prompt,) = candidate.values()
        assert prompt.tools is not None
        return prompt.tools[0]["function"]["description"]

    assert _contents(scored, "system") == {SYSTEM}
    assert _contents(scored, "user") == {USER}
    # Every candidate has the same text, but none is discarded as a duplicate.
    assert len({description(candidate) for candidate in scored}) == len(scored) > 6
    assert description(best) == description(scored[-1])


def test_optimize_prompt__all_roles_allowed__candidates_may_add_messages(
    run_optimizer: RunOptimizer,
) -> None:
    best, scored = run_optimizer(ChatPrompt(user=USER), optimize_prompts=True)

    assert len(_contents(scored, "system")) > 6
    (prompt,) = best.values()
    assert [message["role"] for message in prompt.get_messages()] == ["system", "user"]


@pytest.mark.parametrize(
    "prompt, is_warned",
    [(ChatPrompt(user=USER), True), (ChatPrompt(system=SYSTEM, user=USER), False)],
)
def test_optimize_prompt__no_message_with_allowed_role__warns(
    run_optimizer: RunOptimizer,
    caplog: pytest.LogCaptureFixture,
    monkeypatch: pytest.MonkeyPatch,
    prompt: ChatPrompt,
    is_warned: bool,
) -> None:
    monkeypatch.setattr(logging.getLogger("opik_optimizer"), "propagate", True)

    with caplog.at_level(logging.WARNING, logger="opik_optimizer"):
        _, scored = run_optimizer(prompt)

    assert _contents(scored, "user") == {USER}
    assert ("has no message with a role in optimize_prompts" in caplog.text) is (
        is_warned
    )
