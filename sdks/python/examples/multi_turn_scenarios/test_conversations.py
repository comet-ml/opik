"""Multi-turn conversations: a simulated user plays each test case's persona."""

from pathlib import Path

import opik

import tasks

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def test_conversations(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-conversations", project_name=PROJECT
    )
    suite.sync(HERE / "conversations.yaml")

    result = opik.run_multi_turn_tests(
        test_suite=suite,
        task=tasks.conversation_turn,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
