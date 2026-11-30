import opik
from opik.evaluation import multi_turn

HISTORY = [
    {"role": "user", "content": "earlier"},
    {"role": "assistant", "content": "reply to earlier"},
]
DATA = {"history": HISTORY, "user_turns": ["hi", "bye"]}


def test_run_conversation__user_ends_early__task_gets_each_turn(fake_backend):
    task_calls = []

    def scripted_user(data, messages):
        sent = len(messages[len(data["history"]) :]) // 2
        return data["user_turns"][sent] if sent < len(data["user_turns"]) else None

    @opik.track
    def task(data, messages, thread_id):
        task_calls.append((data, [m["content"] for m in messages], thread_id))
        return f"reply to {messages[-1]['content']}"

    @opik.track
    def conversation():
        return multi_turn.run_conversation(
            task=task, user=scripted_user, data=DATA, max_turns=5
        )

    messages = conversation()
    opik.flush_tracker()

    assert messages == HISTORY + [
        {"role": "user", "content": "hi"},
        {"role": "assistant", "content": "reply to hi"},
        {"role": "user", "content": "bye"},
        {"role": "assistant", "content": "reply to bye"},
    ]
    (first_data, first_messages, first_thread), (_, second_messages, second_thread) = (
        task_calls
    )
    assert first_data == DATA
    assert first_messages == ["earlier", "reply to earlier", "hi"]
    assert second_messages[-3:] == ["hi", "reply to hi", "bye"]
    assert first_thread == second_thread

    turn_spans = fake_backend.trace_trees[0].spans[0].spans
    assert [span.name for span in turn_spans] == ["turn_1", "turn_2"]
    assert all(len(span.spans) == 1 for span in turn_spans)
