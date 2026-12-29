import unittest.mock as mock

import pytest

import opik
from opik import url_helpers
from opik.api_objects import opik_client
from opik.api_objects.dataset import dataset_item
from opik.api_objects.dataset.test_suite import test_suite
from opik.evaluation import multi_turn


def _run_multi_turn_tests(items, task, emulator):
    dataset = mock.MagicMock()
    dataset.name = "conversations"
    dataset.project_name = None
    dataset.get_evaluators.return_value = []
    dataset.get_execution_policy.return_value = {
        "runs_per_item": 1,
        "pass_threshold": 1,
    }
    dataset.__internal_api__stream_items_as_dataclasses__ = mock.MagicMock(
        return_value=iter(items)
    )
    dataset.client = None
    suite = test_suite.TestSuite(name=dataset.name, dataset_=dataset, client=None)

    experiment = mock.Mock(prompts=None, id="experiment-id")
    experiment.name = "conversations-experiment"

    with (
        mock.patch.object(
            opik_client.Opik, "create_experiment", mock.Mock(return_value=experiment)
        ),
        mock.patch.object(url_helpers, "get_experiment_url_by_id", mock.Mock()),
        mock.patch.object(
            multi_turn.message_processors_chain,
            "get_local_emulator_message_processor",
            mock.Mock(return_value=emulator),
        ),
    ):
        multi_turn.run_multi_turn_tests(
            test_suite=suite, task=task, verbose=0, worker_threads=1
        )


def test_run_multi_turn_tests__agent_calls_in_task__logged_as_turns_of_one_thread(
    fake_backend,
):
    @opik.track
    def search(query):
        return ["penne"]

    @opik.track
    def agent(message, thread_id):
        search(message)
        return f"reply to {message}"

    thread_ids = []

    def conversation(data, thread_id):
        thread_ids.append(thread_id)
        for message in data["user_turns"]:
            agent(message, thread_id=thread_id)

    _run_multi_turn_tests(
        items=[dataset_item.DatasetItem(id="item-1", user_turns=["hi", "bye"])],
        task=conversation,
        emulator=fake_backend,
    )
    opik.flush_tracker()

    (trace,) = fake_backend.trace_trees
    assert trace.name == "multi_turn_conversation"
    assert trace.thread_id == thread_ids[0]
    assert trace.output == {
        "input": {
            "messages": [
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": "reply to hi"},
                {"role": "user", "content": "bye"},
            ]
        },
        "output": {"messages": [{"role": "assistant", "content": "reply to bye"}]},
    }

    conversation_span = trace.spans[0]
    assert conversation_span.id == thread_ids[0]
    assert [turn.name for turn in conversation_span.spans] == ["agent", "agent"]
    assert [turn.spans[0].name for turn in conversation_span.spans] == [
        "search",
        "search",
    ]


@pytest.mark.parametrize(
    "text",
    [
        pytest.param("يسمح العقد باسترداد المبلغ", id="arabic"),
        pytest.param("合同允许退款", id="chinese"),
        pytest.param("Le contrat prévoit un délai", id="french"),
    ],
)
def test_run_multi_turn_tests__non_ascii_dict_values__messages_are_readable(
    fake_backend, text
):
    @opik.track
    def agent(message, language, thread_id):
        return {"answer": message, "sources": [message]}

    def conversation(data, thread_id):
        agent(data["question"], "x", thread_id=thread_id)

    _run_multi_turn_tests(
        items=[dataset_item.DatasetItem(id="item-1", question=text)],
        task=conversation,
        emulator=fake_backend,
    )
    opik.flush_tracker()

    (trace,) = fake_backend.trace_trees
    (user,) = trace.output["input"]["messages"]
    (assistant,) = trace.output["output"]["messages"]
    assert user["content"] == f'{{"message": "{text}", "language": "x"}}'
    assert assistant["content"] == f'{{"answer": "{text}", "sources": ["{text}"]}}'
