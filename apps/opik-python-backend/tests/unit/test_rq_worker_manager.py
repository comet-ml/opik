import threading
import time

import pytest
import redis

fakeredis = pytest.importorskip("fakeredis")

from opik_backend import rq_worker_manager
from opik_backend.rq_worker import MetricsWorker
from opik_backend.rq_worker_manager import RqWorkerManager
from opik_backend.utils import redis_utils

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
        if failures:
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
