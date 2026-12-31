import time
from concurrent import futures
from unittest import mock

import pytest

from opik.api_objects import opik_client
from opik.evaluation.engine import evaluation_tasks_executor


def _add_late_done_callback(original_add_done_callback):
    # A future wakes its waiters before it runs its done-callbacks, so on a busy
    # machine a callback can still be pending when wait() returns. The delay makes
    # that ordering certain.
    def add_done_callback(future, callback):
        def late_callback(done_future):
            time.sleep(0.2)
            callback(done_future)

        original_add_done_callback(future, late_callback)

    return add_done_callback


def test_execute__done_callbacks_run_after_wait_returns__every_result_returned():
    with mock.patch.object(
        futures.Future,
        "add_done_callback",
        _add_late_done_callback(futures.Future.add_done_callback),
    ):
        results = evaluation_tasks_executor.execute(
            evaluation_tasks=[lambda: "first", lambda: "second"],
            workers=2,
            verbose=0,
            client=mock.Mock(),
        )

    assert sorted(results) == ["first", "second"]


def test_execute__workers_1__does_not_pin_context_client_after_run():
    evaluation_client = mock.Mock(name="evaluation_client")
    replacement_client = mock.Mock(name="replacement_client")
    opik_client.set_global_client(evaluation_client)

    seen_during_task = []

    def task():
        seen_during_task.append(opik_client.get_global_client())
        return "ok"

    results = evaluation_tasks_executor.execute(
        evaluation_tasks=[task],
        workers=1,
        verbose=0,
        client=evaluation_client,
    )

    assert results == ["ok"]
    assert seen_during_task == [evaluation_client]

    opik_client.set_global_client(replacement_client)
    assert opik_client.get_global_client() is replacement_client


def test_execute__workers_1_with_previous_context_client__restores_it():
    previous_client = mock.Mock(name="previous_client")
    evaluation_client = mock.Mock(name="evaluation_client")
    opik_client.set_global_client(previous_client, context_wise=True)

    evaluation_tasks_executor.execute(
        evaluation_tasks=[lambda: "ok"],
        workers=1,
        verbose=0,
        client=evaluation_client,
    )

    assert opik_client.get_current_client_raw() is previous_client


def test_execute__workers_1_task_raises__restores_context_client():
    previous_client = mock.Mock(name="previous_client")
    evaluation_client = mock.Mock(name="evaluation_client")
    opik_client.set_global_client(previous_client, context_wise=True)

    def task():
        raise RuntimeError("scoring failed")

    with pytest.raises(RuntimeError, match="scoring failed"):
        evaluation_tasks_executor.execute(
            evaluation_tasks=[task],
            workers=1,
            verbose=0,
            client=evaluation_client,
        )

    assert opik_client.get_current_client_raw() is previous_client
