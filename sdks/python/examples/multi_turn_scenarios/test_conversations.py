"""Multi-turn conversations: a simulated user plays each test case's persona."""

from pathlib import Path

import opik
from opik.simulation import SimulatedUser

import commerce_agent

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def test_conversations(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-conversations", project_name=PROJECT
    )
    suite.sync(HERE / "conversations.yaml")

    def conversation(data: dict, thread_id: str) -> None:
        history = data.get("history", [])
        commerce_agent.sessions.start(thread_id, history=history)
        user = SimulatedUser(persona=data["persona"], track=False)

        messages = list(history)
        for turn in range(data.get("max_turns", 5)):
            if turn == 0 and "first_message" in data:
                message = data["first_message"]
            else:
                message = user.generate_response(messages)
            reply = commerce_agent.commerce_agent(message, thread_id)
            messages += [
                {"role": "user", "content": message},
                {"role": "assistant", "content": reply},
            ]

    result = opik.run_multi_turn_tests(
        test_suite=suite,
        task=conversation,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
