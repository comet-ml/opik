"""Multi-turn conversations with your own user in place of the simulated one.

Here the user is a script: it sends each test case's `user_turns` in order, so
every run sends the same messages.
"""

from pathlib import Path

import opik

import commerce_agent

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def test_scripted_conversations(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-scripted-conversations", project_name=PROJECT
    )
    suite.sync(HERE / "scripted_conversations.yaml")

    def conversation(data: dict, thread_id: str) -> None:
        for message in data["user_turns"]:
            commerce_agent.commerce_agent(message, thread_id)

    result = opik.run_multi_turn_tests(
        test_suite=suite,
        task=conversation,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
