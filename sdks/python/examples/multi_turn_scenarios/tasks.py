"""The task that run_multi_turn_tests calls for each user message."""

import commerce_agent


def conversation_turn(data: dict, messages: list[dict], thread_id: str) -> str:
    if thread_id not in commerce_agent.sessions:
        commerce_agent.sessions.start(thread_id, history=messages[:-1])
    return commerce_agent.commerce_agent(messages[-1]["content"], thread_id)
