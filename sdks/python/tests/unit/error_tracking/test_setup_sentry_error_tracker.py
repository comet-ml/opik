import atexit
import logging
import sys
from typing import Any, Dict, List

import pytest
import sentry_sdk

from opik import error_tracking, exceptions
from opik.error_tracking import before_send
from opik.error_tracking.error_filtering import filter_chain_builder

HOST_DSN = "http://host-key@localhost:9/2"


@pytest.fixture(autouse=True)
def isolated_sentry_state(monkeypatch, tmp_path):
    opik_logger = logging.getLogger("opik")
    original_handlers = list(opik_logger.handlers)
    original_excepthook = sys.excepthook
    global_scope = sentry_sdk.get_global_scope()
    global_scope.set_client(None)
    monkeypatch.setenv("OPIK_SENTRY_DSN", "http://opik-key@localhost:9/1")
    # A missing config file makes every OpikConfig() log a warning, which Opik's
    # handlers would report alongside the records under test.
    config_file = tmp_path / "opik.config"
    config_file.write_text("[opik]\n")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_file))
    monkeypatch.setattr(atexit, "register", lambda *args, **kwargs: None)

    with sentry_sdk.isolation_scope(), sentry_sdk.new_scope():
        yield

    opik_logger.handlers = original_handlers
    sys.excepthook = original_excepthook
    global_scope.set_client(None)


@pytest.fixture
def opik_events(monkeypatch) -> List[Dict[str, Any]]:
    # The process-wide chain keeps quota counters other tests may have used up.
    monkeypatch.setattr(
        before_send, "sentry_filter_chain", filter_chain_builder.build_filter_chain()
    )
    events: List[Dict[str, Any]] = []
    real_callback = before_send.callback

    def recording_callback(event, hint):
        processed_event = real_callback(event, hint)
        if processed_event is not None:
            events.append(processed_event)
        return None

    monkeypatch.setattr(before_send, "callback", recording_callback)
    return events


def _init_host_sentry_client(host_events: List[Dict[str, Any]]) -> None:
    def record(event, hint):
        host_events.append(event)
        return None

    # Without the default integrations, so the host's own logging integration doesn't
    # legitimately pick up Opik's log records.
    sentry_sdk.init(dsn=HOST_DSN, default_integrations=False, before_send=record)


def test_setup_sentry_error_tracker__host_client_initialized_before__host_setup_untouched(
    opik_events,
):
    host_events: List[Dict[str, Any]] = []
    _init_host_sentry_client(host_events)
    host_client = sentry_sdk.get_client()
    handlers_before = list(logging.getLogger("opik").handlers)
    excepthook_before = sys.excepthook

    error_tracking.setup_sentry_error_tracker()
    logging.getLogger("opik.some_module").warning("opik warning")

    assert sentry_sdk.get_client() is host_client
    assert logging.getLogger("opik").handlers == handlers_before
    assert sys.excepthook is excepthook_before
    assert host_events == []
    assert opik_events == []


def test_setup_sentry_error_tracker__host_client_initialized_after__nothing_from_opik_reaches_it(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()
    opik_logger = logging.getLogger("opik.some_module")
    opik_logger.warning("opik warning before the host client exists")

    host_events: List[Dict[str, Any]] = []
    _init_host_sentry_client(host_events)
    opik_logger.info("opik info after the host client exists")
    opik_logger.warning("opik warning after the host client exists")
    sys.excepthook(
        exceptions.OpikException,
        exceptions.OpikException("opik exception after the host client exists"),
        None,
    )
    sentry_sdk.capture_message("host message")

    assert len(opik_events) == 1
    assert len(host_events) == 1
    host_event = host_events[0]
    assert host_event["message"] == "host message"
    assert "opik-sdk-context" not in host_event.get("contexts", {})
    assert "installation_type" not in host_event.get("tags", {})
    breadcrumb_messages = [
        breadcrumb.get("message")
        for breadcrumb in host_event.get("breadcrumbs", {}).get("values", [])
    ]
    assert "opik info after the host client exists" not in breadcrumb_messages


def test_setup_sentry_error_tracker__no_host_client__opik_error_reported_without_frame_data(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()

    def fail_with_local_variable():
        trace_input = "user data"  # noqa: F841
        raise ValueError("failure inside opik")

    try:
        fail_with_local_variable()
    except ValueError:
        logging.getLogger("opik.some_module").error("opik error", exc_info=True)

    assert len(opik_events) == 1
    event = opik_events[0]
    frames = event["exception"]["values"][0]["stacktrace"]["frames"]
    assert frames
    for frame in frames:
        assert "vars" not in frame
        assert "context_line" not in frame
    assert not event.get("server_name")
