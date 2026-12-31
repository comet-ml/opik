import atexit
import logging
import subprocess
import sys
import threading
from typing import Any, Dict, List

import pytest
import sentry_sdk

from opik import error_tracking, exceptions
from opik.api_objects import search_helpers
from opik.cli.local_runner import _run
from opik.error_tracking import before_send, sentry_scope
from opik.error_tracking.error_filtering import filter_chain_builder
from opik.rest_api.core import api_error

HOST_DSN = "http://host-key@localhost:9/2"


@pytest.fixture(autouse=True)
def isolated_sentry_state(monkeypatch, tmp_path):
    opik_logger = logging.getLogger("opik")
    original_handlers = list(opik_logger.handlers)
    original_excepthook = sys.excepthook
    global_scope = sentry_sdk.Scope.get_global_scope()
    global_scope.set_client(None)
    global_scope.clear()
    monkeypatch.setattr(global_scope, "_event_processors", [])
    monkeypatch.setattr(sentry_sdk.scope, "global_event_processors", [])
    monkeypatch.setattr(sentry_scope, "_isolation_scope", None)
    monkeypatch.setattr(sentry_scope, "_current_scope", None)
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
    global_scope.clear()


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


def _breadcrumb_messages(event: Dict[str, Any]) -> List[str]:
    return [
        breadcrumb.get("message")
        for breadcrumb in event.get("breadcrumbs", {}).get("values", [])
    ]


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
    opik_logger.info("opik info before the host client exists")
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
    _run._capture_cli_error(RuntimeError("cli error"), "cli_error_type")
    sentry_sdk.capture_message("host message")

    assert len(opik_events) == 1
    assert len(host_events) == 1
    host_event = host_events[0]
    assert host_event["message"] == "host message"
    assert "opik-sdk-context" not in host_event.get("contexts", {})
    assert "installation_type" not in host_event.get("tags", {})
    assert _breadcrumb_messages(host_event) == []


def test_setup_sentry_error_tracker__no_host_client__opik_client_not_visible_to_host(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()

    sentry_sdk.capture_message("host message without a host client")

    assert not sentry_sdk.is_initialized()
    assert opik_events == []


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


def test_setup_sentry_error_tracker__search_limit_warnings__not_reported_and_quota_kept(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()

    for _ in range(filter_chain_builder.DEFAULT_WARNING_QUOTA + 1):
        search_helpers.warn_if_limit_reached(["row"], max_results=1)
    logging.getLogger("opik.some_module").warning("real warning")

    assert [event["logentry"]["message"] for event in opik_events] == ["real warning"]
    assert _breadcrumb_messages(opik_events[0]) == []


def test_reporting_scope__tag_set_inside__carried_by_reports_from_other_threads(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()
    with sentry_scope.reporting_scope() as can_report:
        assert can_report
        sentry_sdk.set_tag("cli_command", "opik-connect")

    thread = threading.Thread(
        target=logging.getLogger("opik.some_module").warning,
        args=("opik warning from another thread",),
    )
    thread.start()
    thread.join()

    assert len(opik_events) == 1
    assert opik_events[0]["tags"]["cli_command"] == "opik-connect"


def test_capture_cli_error__no_host_client__reported_with_cli_details(opik_events):
    error_tracking.setup_sentry_error_tracker()

    _run._capture_cli_error(
        RuntimeError("cli error"), "cli_error_type", workspace="some-workspace"
    )

    assert len(opik_events) == 1
    event = opik_events[0]
    assert event["tags"]["error_type"] == "cli_error_type"
    assert event["contexts"]["cli_error"] == {"workspace": "some-workspace"}


def test_setup_sentry_error_tracker__api_error_reported__response_headers_removed(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()
    not_found_error = api_error.ApiError(
        status_code=404,
        headers={"set-cookie": "AWSALB=load-balancer-cookie"},
        body={"errors": ["Dataset not found"]},
    )
    opik_logger = logging.getLogger("opik.some_module")

    opik_logger.info("request failed: %s", not_found_error)
    opik_logger.warning("request failed: %s", not_found_error)
    sys.excepthook(api_error.ApiError, not_found_error, None)

    assert len(opik_events) == 2
    for event in opik_events:
        assert "load-balancer-cookie" not in repr(event)
    assert (
        opik_events[1]["exception"]["values"][0]["value"]
        == "status_code: 404, body: {'errors': ['Dataset not found']}"
    )


def test_setup_sentry_error_tracker__sentry_scope_helpers_fail__logging_and_previous_excepthook_unaffected(
    monkeypatch, opik_events
):
    previous_excepthook_calls = []
    monkeypatch.setattr(
        sys, "excepthook", lambda *args: previous_excepthook_calls.append(args)
    )
    error_tracking.setup_sentry_error_tracker()

    def broken_scope_helper(*args, **kwargs):
        raise AttributeError("removed in a future sentry-sdk")

    monkeypatch.setattr(sentry_sdk.scope, "use_isolation_scope", broken_scope_helper)

    logging.getLogger("opik.some_module").warning("opik warning")
    sys.excepthook(exceptions.OpikException, exceptions.OpikException("uncaught"), None)

    assert len(previous_excepthook_calls) == 1
    assert opik_events == []


def test_import_opik__in_a_child_process_of_the_tests__error_reporting_not_set_up():
    child_script = (
        "import opik\n"
        "from opik.error_tracking import sentry_scope\n"
        "with sentry_scope.reporting_scope() as can_report:\n"
        "    print(can_report)\n"
    )

    completed = subprocess.run(
        [sys.executable, "-c", child_script],
        capture_output=True,
        text=True,
        timeout=120,
    )

    assert completed.returncode == 0, completed.stderr
    assert completed.stdout.strip().splitlines()[-1] == "False"


def test_setup_sentry_error_tracker__host_non_global_client__nothing_from_opik_reaches_it(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()
    host_events: List[Dict[str, Any]] = []
    host_client = sentry_sdk.Client(
        dsn=HOST_DSN,
        default_integrations=False,
        before_send=lambda event, hint: host_events.append(event) or None,
    )
    host_scope = sentry_sdk.Scope()
    host_scope.set_client(host_client)
    opik_logger = logging.getLogger("opik.some_module")

    with sentry_sdk.scope.use_scope(host_scope):
        opik_logger.info("opik info inside the host's scope")
        opik_logger.warning("opik warning inside the host's scope")
        sys.excepthook(
            exceptions.OpikException,
            exceptions.OpikException("opik exception inside the host's scope"),
            None,
        )
        sentry_sdk.capture_message("host message")
    opik_logger.warning("opik warning outside the host's scope")

    assert [event["message"] for event in host_events] == ["host message"]
    assert "opik-sdk-context" not in host_events[0].get("contexts", {})
    assert _breadcrumb_messages(host_events[0]) == []
    assert [event["logentry"]["message"] for event in opik_events] == [
        "opik warning outside the host's scope"
    ]


@pytest.mark.parametrize(
    "register_event_processor",
    [
        sentry_sdk.scope.add_global_event_processor,
        lambda processor: sentry_sdk.Scope.get_global_scope().add_event_processor(
            processor
        ),
    ],
    ids=["process_wide", "on_global_scope"],
)
def test_setup_sentry_error_tracker__host_registers_event_processor__opik_reports_nothing(
    opik_events, register_event_processor
):
    error_tracking.setup_sentry_error_tracker()
    processed_events: List[Dict[str, Any]] = []
    register_event_processor(
        lambda event, hint: processed_events.append(event) or event
    )

    logging.getLogger("opik.some_module").warning("opik warning")
    sys.excepthook(exceptions.OpikException, exceptions.OpikException("uncaught"), None)

    assert processed_events == []
    assert opik_events == []


def test_setup_sentry_error_tracker__host_data_on_sentry_global_scope__not_on_opik_events(
    opik_events,
):
    error_tracking.setup_sentry_error_tracker()
    global_scope = sentry_sdk.Scope.get_global_scope()
    global_scope.set_tag("host_tag", "host-value")
    global_scope.set_user({"email": "host-user@example.com"})
    global_scope.set_context("host_context", {"key": "host-value"})

    logging.getLogger("opik.some_module").warning("opik warning")

    assert len(opik_events) == 1
    assert "host-value" not in repr(opik_events[0])
    assert "host-user@example.com" not in repr(opik_events[0])


def test_setup_sentry_error_tracker__sentry_environment_variables_set__ignored_by_opik_client(
    monkeypatch, opik_events
):
    monkeypatch.setenv("SENTRY_SPOTLIGHT", "http://127.0.0.1:9/stream")
    monkeypatch.setenv("SENTRY_DEBUG", "true")
    monkeypatch.setenv("SENTRY_ENVIRONMENT", "host-environment")
    error_tracking.setup_sentry_error_tracker()

    logging.getLogger("opik.some_module").warning("opik warning")
    with sentry_scope.reporting_scope():
        opik_sentry_client = sentry_sdk.get_client()

    assert opik_events[0]["environment"] == "production"
    assert getattr(opik_sentry_client, "spotlight", None) is None
    assert opik_sentry_client.options["debug"] is False
