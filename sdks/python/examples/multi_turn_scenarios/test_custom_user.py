"""Multi-turn conversations with your own user in place of the simulated one.

Here the user is a script: it sends each test case's `user_turns` in order,
then ends the conversation. The same hook fits any user simulator you already
have, and returning None is how it stops a conversation.
"""

from pathlib import Path

import opik

import commerce_agent

HERE = Path(__file__).parent
PROJECT = "commerce-agent"


def scripted_user(data: dict, messages: list[dict]) -> str | None:
    sent = sum(message["role"] == "user" for message in messages)
    user_turns = data["user_turns"]
    return user_turns[sent] if sent < len(user_turns) else None


def test_custom_user(simulated_world):
    suite = opik.Opik().get_or_create_test_suite(
        name="commerce-agent-scripted-conversations", project_name=PROJECT
    )
    suite.sync(HERE / "scripted_conversations.yaml")

    def conversation_turn(data: dict, messages: list[dict], thread_id: str) -> str:
        if thread_id not in commerce_agent.sessions:
            commerce_agent.sessions.start(thread_id, history=messages[:-1])
        return commerce_agent.commerce_agent(messages[-1]["content"], thread_id)

    result = opik.run_multi_turn_tests(
        test_suite=suite,
        task=conversation_turn,
        user=scripted_user,
        scoring_tool_strategy="always",
        verbose=1,
    )

    assert result.all_items_passed, f"{result.items_passed}/{result.items_total} passed"
