"""Multi-turn conversations: a simulated user plays each test case's persona."""

from pathlib import Path

import opik

import commerce_agent

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def test_conversations(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-conversations", project_name=PROJECT
    )
    suite.sync(HERE / "conversations.yaml")

    def conversation_turn(data: dict, messages: list[dict], thread_id: str) -> str:
        if thread_id not in commerce_agent.sessions:
            commerce_agent.sessions.start(thread_id, history=messages[:-1])
        return commerce_agent.commerce_agent(messages[-1]["content"], thread_id)

    result = opik.run_multi_turn_tests(
        test_suite=suite,
        task=conversation_turn,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
