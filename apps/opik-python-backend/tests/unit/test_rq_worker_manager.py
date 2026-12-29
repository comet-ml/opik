import os
import socket
import threading
import time
from types import SimpleNamespace

import pytest
import redis

fakeredis = pytest.importorskip("fakeredis")

from opik_backend import create_app, rq_worker_manager
from opik_backend.rq_worker import MetricsWorker
from opik_backend.rq_worker_manager import RqWorkerManager, WorkerThread
from opik_backend.utils import redis_utils
from rq import Queue, Worker
from rq.exceptions import StopRequested
from rq.serializers import JSONSerializer

WAIT_SECONDS = 10


class DequeueScript:
    """Replaces RQ's blocking dequeue: raises the scripted errors, then blocks until released."""

    def __init__(self, errors):
        self.errors = list(errors)
        self.connections = []
        self.blocked = threading.Event()
        self.release = threading.Event()

    def __call__(self, worker, *args, **kwargs):
        self.connections.append(worker.connection)
        if self.errors:
            raise self.errors.pop(0)
        self.blocked.set()
        self.release.wait(WAIT_SECONDS)
        return None


@pytest.fixture
def redis_server(monkeypatch):
    server = fakeredis.FakeServer()
    monkeypatch.setattr(
        redis_utils, "create_redis_client", lambda: fakeredis.FakeRedis(server=server), raising=False
    )
    monkeypatch.setattr(redis_utils, "get_redis_client", lambda: fakeredis.FakeRedis(server=server))
    return server


@pytest.fixture
def start_manager(monkeypatch, redis_server):
    started = []

    def start(errors, backoff=0.01):
        script = DequeueScript(errors)
        monkeypatch.setenv("OPTSTUDIO_MAX_CONCURRENT_JOBS", "1")
        monkeypatch.setattr(rq_worker_manager, "RESTART_BACKOFF_INITIAL_SECONDS", backoff, raising=False)
        monkeypatch.setattr(
            MetricsWorker, "dequeue_job_and_maintain_ttl", lambda self, *a, **kw: script(self, *a, **kw)
        )
        manager = RqWorkerManager()
        started.append((manager, script))
        manager.start()
        return manager, script

    yield start

    for manager, script in started:
        manager.should_stop.set()
        script.release.set()
        for worker_thread in manager.worker_threads:
            worker_thread.join(timeout=WAIT_SECONDS)


@pytest.mark.parametrize(
    "error",
    [
        pytest.param(redis.exceptions.ConnectionError("Connection refused"), id="connection-error"),
        pytest.param(redis.exceptions.TimeoutError("Timeout reading from socket"), id="timeout"),
        pytest.param(redis.exceptions.ResponseError("UNBLOCKED force unblock"), id="failover"),
    ],
)
def test_worker_restarts_after_redis_error(start_manager, error):
    manager, script = start_manager([error])

    assert script.blocked.wait(WAIT_SECONDS)
    assert manager.worker_threads[0].is_alive()
    assert len(script.connections) == 2
    assert script.connections[0] is not script.connections[1]


def test_worker_restarts_when_its_death_could_not_be_registered(start_manager, monkeypatch):
    register_death = MetricsWorker.register_death
    failures = [redis.exceptions.ConnectionError("Connection refused")]

    def fail_once(self):
        if failures and self.birth_date:
            raise failures.pop()
        register_death(self)

    monkeypatch.setattr(MetricsWorker, "register_death", fail_once)
    _, script = start_manager([redis.exceptions.ConnectionError("Connection refused")])

    assert script.blocked.wait(WAIT_SECONDS)
    assert not failures


def test_worker_restarts_when_redis_is_down_at_creation(start_manager, monkeypatch, redis_server):
    attempts = []

    def create_client():
        attempts.append(1)
        if len(attempts) <= 2:
            raise redis.exceptions.ConnectionError("Connection refused")
        return fakeredis.FakeRedis(server=redis_server)

    monkeypatch.setattr(redis_utils, "create_redis_client", create_client)
    _, script = start_manager([])

    assert script.blocked.wait(WAIT_SECONDS)
    assert len(attempts) == 3


def test_worker_does_not_restart_after_requested_stop(start_manager):
    manager, script = start_manager([])
    assert script.blocked.wait(WAIT_SECONDS)
    thread = manager.worker_threads[0].thread

    threading.Timer(0.2, script.release.set).start()
    manager.stop()

    assert not thread.is_alive()
    assert len(script.connections) == 1


def test_stop_interrupts_restart_backoff(start_manager, monkeypatch):
    monkeypatch.setattr(rq_worker_manager, "RESTART_BACKOFF_MAX_SECONDS", 60.0)
    manager, script = start_manager([redis.exceptions.TimeoutError("Timeout")], backoff=60.0)
    worker_thread = manager.worker_threads[0]
    deadline = time.monotonic() + WAIT_SECONDS
    while not (script.connections and worker_thread.worker is None) and time.monotonic() < deadline:
        time.sleep(0.01)

    started_at = time.monotonic()
    manager.stop()

    assert not worker_thread.is_alive()
    assert time.monotonic() - started_at < 5
    assert len(script.connections) == 1


def test_worker_replaces_stale_registration(start_manager, redis_server):
    name = f"{socket.gethostname()}-{os.getpid()}-0"
    key = f"rq:worker:{name}"
    client = fakeredis.FakeRedis(server=redis_server)
    client.hset(key, mapping={"birth": "2020-01-01T00:00:00.000000Z", "stale": "1"})
    client.sadd("rq:workers", key)

    manager, script = start_manager([])
    assert script.blocked.wait(WAIT_SECONDS)
    assert len(script.connections) == 1
    assert not client.hexists(key, "stale")
    assert client.smembers("rq:workers") == {key.encode()}

    script.release.set()
    manager.stop()
    assert client.smembers("rq:workers") == set()


def test_worker_does_not_start_when_stop_is_requested_during_setup(monkeypatch, redis_server):
    manager = RqWorkerManager()
    worked = []
    monkeypatch.setattr(MetricsWorker, "register_death", lambda self: manager.should_stop.set())
    monkeypatch.setattr(MetricsWorker, "work", lambda self, **kw: worked.append(1))
    worker_thread = WorkerThread(index=0)

    manager._run_worker(worker_thread)

    assert not worked
    assert worker_thread.worker is None


@pytest.fixture
def restart_delays(monkeypatch, redis_server):
    """Runs a worker with a fake clock and returns the delays before each restart."""

    def run(setup_seconds, work_seconds):
        clock = SimpleNamespace(now=0.0)
        monkeypatch.setattr(rq_worker_manager, "time", SimpleNamespace(monotonic=lambda: clock.now))
        manager = RqWorkerManager()
        delays = []
        runs = iter(work_seconds)

        def create_client():
            clock.now += setup_seconds
            return fakeredis.FakeRedis(server=redis_server)

        def work(self, **kwargs):
            clock.now += next(runs)
            raise redis.exceptions.ConnectionError("Connection refused")

        def wait(delay):
            delays.append(delay)
            if len(delays) == len(work_seconds):
                manager.should_stop.set()

        monkeypatch.setattr(redis_utils, "create_redis_client", create_client)
        monkeypatch.setattr(MetricsWorker, "work", work)
        monkeypatch.setattr(manager.should_stop, "wait", wait)
        manager._run_worker(WorkerThread(index=0))
        return delays

    return run


def test_restart_delay_doubles_up_to_the_maximum(restart_delays):
    assert restart_delays(setup_seconds=0, work_seconds=[0] * 7) == [1, 2, 4, 8, 16, 30, 30]


def test_restart_delay_resets_after_a_long_run(restart_delays):
    assert restart_delays(setup_seconds=0, work_seconds=[0, 0, 0, 31, 0]) == [1, 2, 4, 1, 2]


def test_slow_setup_does_not_reset_the_restart_delay(restart_delays):
    assert restart_delays(setup_seconds=40, work_seconds=[0] * 4) == [1, 2, 4, 8]


def wait_until(condition):
    deadline = time.monotonic() + WAIT_SECONDS
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.01)
    assert condition()


@pytest.fixture
def running_manager(monkeypatch, redis_server):
    monkeypatch.setenv("OPTSTUDIO_MAX_CONCURRENT_JOBS", "1")
    manager = RqWorkerManager()
    client = fakeredis.FakeRedis(server=redis_server)
    manager.start()
    worker_thread = manager.worker_threads[0]
    wait_until(lambda: worker_thread.worker is not None and worker_thread.worker.get_state() == "idle")
    yield manager, Queue("opik:optimizer-cloud", connection=client, serializer=JSONSerializer)
    manager.stop()


def test_idle_worker_stops_promptly(running_manager):
    manager, _ = running_manager
    thread = manager.worker_threads[0].thread

    started_at = time.monotonic()
    manager.stop()

    assert not thread.is_alive()
    assert time.monotonic() - started_at < 5


def test_idle_worker_still_takes_jobs_after_several_empty_polls(running_manager, monkeypatch):
    executed = []
    monkeypatch.setattr(MetricsWorker, "execute_job", lambda self, job, queue: executed.append(job.id))
    _, queue = running_manager
    time.sleep(3)

    job = queue.enqueue("builtins.print")

    wait_until(lambda: executed == [job.id])


def test_busy_worker_finishes_its_job_and_takes_no_other(running_manager, monkeypatch):
    executing, finish, finished = threading.Event(), threading.Event(), []

    def execute_job(self, job, queue):
        executing.set()
        finish.wait(WAIT_SECONDS)
        finished.append(job.id)

    monkeypatch.setattr(MetricsWorker, "execute_job", execute_job)
    manager, queue = running_manager
    thread = manager.worker_threads[0].thread
    first = queue.enqueue("builtins.print")
    assert executing.wait(WAIT_SECONDS)
    second = queue.enqueue("builtins.print")

    threading.Timer(0.5, finish.set).start()
    manager.stop()

    assert not thread.is_alive()
    assert finished == [first.id]
    assert queue.job_ids == [second.id]


def test_job_dequeued_after_a_stop_request_goes_back_to_the_front(monkeypatch, redis_server):
    client = fakeredis.FakeRedis(server=redis_server)
    queue = Queue("opik:optimizer-cloud", connection=client, serializer=JSONSerializer)
    jobs = [queue.enqueue("builtins.print"), queue.enqueue("builtins.print")]
    worker = MetricsWorker([queue], connection=client, serializer=JSONSerializer)
    dequeue = Worker.dequeue_job_and_maintain_ttl
    dequeued = []

    def stop_while_dequeuing(self, *args):
        result = dequeue(self, *args)
        dequeued.append(result[0].id)
        self.stop_after_current_job()
        return result

    monkeypatch.setattr(Worker, "dequeue_job_and_maintain_ttl", stop_while_dequeuing)

    with pytest.raises(StopRequested):
        worker.dequeue_job_and_maintain_ttl(10)

    assert dequeued == [jobs[0].id]
    assert queue.job_ids == [job.id for job in jobs]
    assert queue.intermediate_queue.get_job_ids() == []


def test_app_starts_workers_when_redis_is_down(monkeypatch):
    def ping_fails():
        raise redis.exceptions.ConnectionError("Connection refused")

    started = []
    monkeypatch.setenv("RQ_WORKER_ENABLED", "true")
    monkeypatch.setattr(redis_utils, "get_redis_client", lambda: SimpleNamespace(ping=ping_fails, close=lambda: None))
    monkeypatch.setattr(rq_worker_manager, "init_rq_worker", started.append)

    app = create_app(should_init_executor=False)

    assert started == [app]
