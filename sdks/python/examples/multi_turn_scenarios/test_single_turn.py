"""Single turn: one user message, to check what the agent does first."""

from pathlib import Path

import opik
from opik import id_helpers

import commerce_agent

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def test_single_turn(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-single-turn", project_name=PROJECT
    )
    suite.sync(HERE / "single_turn.yaml")

    def single_turn(data: dict) -> str:
        thread_id = id_helpers.generate_id()
        commerce_agent.sessions.start(thread_id, history=data.get("history", []))
        return commerce_agent.commerce_agent(data["message"], thread_id)

    result = opik.run_tests(
        test_suite=suite,
        task=single_turn,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
