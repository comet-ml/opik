import contextlib
import pathlib
import subprocess
from unittest import mock

import pytest

from opik.configurator.mcp import install, spec, targets, verification
from opik.configurator.mcp import view as mcp_view


class RecordingView(mcp_view.InstallView):
    """Captures narration so tests assert on intent, not on log strings."""

    #: Set to script the host prompt; ``None`` uses the inherited numbered menu.
    host_choice = None

    def __init__(self):
        self.choose_calls = []
        self.sign_ins = []
        self.plans = []
        self.steps = []
        self.target_results = []
        self.verifications = []
        self.done_calls = []
        self.skips = []
        self.problems = []
        self.notes = []

    def plan(self, deployment, transport, needs_sign_in):
        self._needs_sign_in = needs_sign_in
        self.plans.append((deployment, transport))

    @contextlib.contextmanager
    def step(self, description):
        self.steps.append(description)
        yield

    #: The exit status the scripted sign-in returns.
    sign_in_returncode = 0

    def sign_in(self, client_display_name, command):
        self.sign_ins.append((client_display_name, list(command)))
        return self.sign_in_returncode

    def results(self, results):
        self.target_results.extend(results)

    def verification(self, succeeded, detail):
        self.verifications.append((succeeded, detail))

    def done(self):
        self.done_calls.append(True)

    def skipped(self, message):
        self.skips.append(message)

    def problem(self, message):
        self.problems.append(message)

    def note(self, message):
        self.notes.append(message)

    def choose_hosts(self, title, candidates):
        self.choose_calls.append((title, list(candidates)))
        if self.host_choice is not None:
            return list(self.host_choice)
        return mcp_view.numbered_menu(title, candidates)

    @property
    def said(self) -> str:
        """Everything shown to the user, for substring assertions."""
        return " ".join(
            self.problems
            + self.skips
            + self.notes
            + [d for _, d in self.verifications]
            + [r.detail for r in self.target_results]
            + [f"{d} {t}" for d, t in self.plans]
        )


# Captured before the autouse fixtures below stub them out, so the tests that
# exercise these functions directly get the real implementation rather than the
# network-safety mock every other test relies on.
_REAL_VERIFY = install._verify
_REAL_WORKSPACE_AMBIGUITY = install._workspace_ambiguity


@pytest.fixture(autouse=True)
def interactive(monkeypatch):
    """Default to a terminal; the headless cases opt out explicitly.

    Pytest runs with stdin detached, so without this the new headless guard would
    silently rewrite what every prompt-driven test is exercising.
    """
    monkeypatch.setattr(install.interactive_helpers, "is_interactive", lambda: True)


@pytest.fixture(autouse=True)
def prefetch_run(monkeypatch):
    """Stub the pre-fetch subprocess so tests never shell out to uv."""
    run_mock = mock.Mock(
        return_value=subprocess.CompletedProcess([], 0, stdout="", stderr="")
    )
    monkeypatch.setattr(install.subprocess, "run", run_mock)
    return run_mock


@pytest.fixture(autouse=True)
def verify(monkeypatch):
    """Stub post-install verification so tests never reach the network."""
    verify_mock = mock.Mock(
        return_value=verification.VerificationResult(True, "connected to workspace ws")
    )
    monkeypatch.setattr(install, "_verify", verify_mock)
    return verify_mock


@pytest.fixture(autouse=True)
def unambiguous_workspace(monkeypatch):
    """Default every test to a workspace that needs no disambiguation."""
    monkeypatch.setattr(install, "_workspace_ambiguity", lambda **kwargs: None)


@pytest.fixture(autouse=True)
def no_hosted_mcp(monkeypatch):
    """Default every test to the uvx fallback: no hosted MCP server detected.

    Tests that exercise the remote path override this within the test body.
    """
    monkeypatch.setattr(
        install.mcp_detection, "detect_hosted_mcp_server", lambda **kwargs: None
    )
    monkeypatch.setattr(
        install.mcp_detection, "detect_open_source_mcp_server", lambda **kwargs: None
    )


def _make_args(**overrides):
    args = dict(
        view=RecordingView(),
        api_key="some-key",
        workspace="ws",
        base_url="https://www.comet.com/",
        api_url="https://www.comet.com/opik/api/",
        use_local=False,
        self_hosted_comet=False,
        check_tls_certificate=True,
        force_local_server=False,
    )
    args.update(overrides)
    return args


def _target(key, detected, install_fn):
    return targets.HostTarget(
        key=key,
        display_name=key,
        config_path=lambda: pathlib.Path("/dev/null"),
        top_level_key="mcpServers",
        is_detected=lambda: detected,
        install=install_fn,
    )


def test_setup_mcp_server__uvx_missing__does_not_install(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: None)
    install_spy = mock.Mock()
    monkeypatch.setattr(
        targets, "HOST_TARGETS", [_target("claude-code", True, install_spy)]
    )

    install.setup_mcp_server(**_make_args())

    install_spy.assert_not_called()


def test_setup_mcp_server__no_host_detected__does_not_install(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock()
    monkeypatch.setattr(
        targets, "HOST_TARGETS", [_target("cursor", False, install_spy)]
    )

    install.setup_mcp_server(**_make_args())

    install_spy.assert_not_called()


def test_setup_mcp_server__no_host__manual_config_redacts_api_key(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    monkeypatch.setattr(
        targets, "HOST_TARGETS", [_target("cursor", False, mock.Mock())]
    )

    install.setup_mcp_server(**(args := _make_args()))

    logged = args["view"].said
    assert "some-key" not in logged
    assert "***REDACTED***" in logged


def test_setup_mcp_server__single_host_selected__installs(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")  # confirm the host

    install.setup_mcp_server(**_make_args())

    install_spy.assert_called_once()
    spec = install_spy.call_args.args[0]
    assert spec.command == "/usr/bin/uvx"
    assert spec.args == ["opik-mcp"]
    assert spec.env["OPIK_API_KEY"] == "some-key"


def test_setup_mcp_server__menu_lists_detected_hosts(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    monkeypatch.setattr(
        targets,
        "HOST_TARGETS",
        [
            _target("Claude Code", True, mock.Mock()),
            _target("Cursor", True, mock.Mock()),
            _target("VS Code Copilot", False, mock.Mock()),
        ],
    )
    prompts = []

    def fake_input(message):
        prompts.append(message)
        return "4"  # Skip (2 hosts -> 1,2 hosts, 3 not listed, 4 skip)

    monkeypatch.setattr("builtins.input", fake_input)

    install.setup_mcp_server(**_make_args())

    assert "Claude Code" in prompts[0]
    assert "Cursor" in prompts[0]
    assert "VS Code Copilot" not in prompts[0]


def test_setup_mcp_server__the_menu_installs_the_one_client_chosen(monkeypatch):
    """The fallback menu takes one client, like the picker it stands in for."""
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    claude_spy = mock.Mock(return_value=targets.InstallResult("Claude", True, "Added"))
    cursor_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    vscode_spy = mock.Mock(return_value=targets.InstallResult("VS Code", True, "Added"))
    monkeypatch.setattr(
        targets,
        "HOST_TARGETS",
        [
            _target("Claude Code", True, claude_spy),
            _target("Cursor", True, cursor_spy),
            _target("VS Code Copilot", True, vscode_spy),
        ],
    )
    answers = iter(["1,3", "3"])  # The comma answer is refused, then VS Code.
    monkeypatch.setattr("builtins.input", lambda message: next(answers))

    install.setup_mcp_server(**_make_args())

    vscode_spy.assert_called_once()
    claude_spy.assert_not_called()
    cursor_spy.assert_not_called()


def test_setup_mcp_server__invalid_menu_choice_then_valid__retries(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    claude_spy = mock.Mock(return_value=targets.InstallResult("Claude", True, "Added"))
    cursor_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(
        targets,
        "HOST_TARGETS",
        [_target("Claude Code", True, claude_spy), _target("Cursor", True, cursor_spy)],
    )
    # invalid (non-digit), out-of-range, then a valid single choice
    monkeypatch.setattr("builtins.input", mock.Mock(side_effect=["x", "99", "2"]))

    install.setup_mcp_server(**_make_args())

    cursor_spy.assert_called_once()
    claude_spy.assert_not_called()


def test_setup_mcp_server__select_subset__installs_only_chosen(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    claude_spy = mock.Mock(return_value=targets.InstallResult("Claude", True, "Added"))
    cursor_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(
        targets,
        "HOST_TARGETS",
        [_target("Claude Code", True, claude_spy), _target("Cursor", True, cursor_spy)],
    )
    monkeypatch.setattr("builtins.input", lambda message: "2")  # only Cursor

    install.setup_mcp_server(**_make_args())

    claude_spy.assert_not_called()
    cursor_spy.assert_called_once()


def test_setup_mcp_server__user_skips__does_not_install(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock()
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "n")  # decline

    install.setup_mcp_server(**_make_args())

    install_spy.assert_not_called()


def test_setup_mcp_server__prefetches_opik_mcp_before_install(
    monkeypatch, prefetch_run
):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    commands = [call.args[0] for call in prefetch_run.call_args_list]
    # `uv tool run`, not `uv tool install`: the point is to warm the cache for the
    # command the client will run, not to put a shim on the user's PATH.
    assert any(cmd[1:] == ["tool", "run", "opik-mcp", "--help"] for cmd in commands)
    install_spy.assert_called_once()


def test_setup_mcp_server__prefetch_failure__is_non_fatal(monkeypatch, prefetch_run):
    prefetch_run.return_value = subprocess.CompletedProcess(
        [], 1, stdout="", stderr="network unreachable"
    )
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    install_spy.assert_called_once()


def test_setup_mcp_server__prefetch_raises_oserror__is_non_fatal(
    monkeypatch, prefetch_run
):
    prefetch_run.side_effect = OSError("uv vanished mid-flight")
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())  # must not raise

    install_spy.assert_called_once()


def test_setup_mcp_server__skip__does_not_prefetch(monkeypatch, prefetch_run):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, mock.Mock())])
    monkeypatch.setattr("builtins.input", lambda message: "n")  # decline

    install.setup_mcp_server(**_make_args())

    prefetch_run.assert_not_called()


def test_setup_mcp_server__install_failure__is_reported(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(
        return_value=targets.InstallResult("Cursor", False, "could not write config")
    )
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")  # confirm the host

    install.setup_mcp_server(**(args := _make_args()))

    install_spy.assert_called_once()
    logged = args["view"].said
    assert "could not write config" in logged


def test_setup_mcp_server__hosted_detected__installs_remote_spec(monkeypatch):
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_hosted_mcp_server",
        lambda **kwargs: "https://dev.comet.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    install_spy.assert_called_once()
    server_spec = install_spy.call_args.args[0]
    assert isinstance(server_spec, spec.RemoteServerSpec)
    assert server_spec.url == "https://dev.comet.com/opik/api/v1/mcp"
    assert server_spec.needs_sign_in is True


def test_setup_mcp_server__hosted_detected__does_not_prefetch(
    monkeypatch, prefetch_run
):
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_hosted_mcp_server",
        lambda **kwargs: "https://dev.comet.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    prefetch_run.assert_not_called()
    install_spy.assert_called_once()


def test_setup_mcp_server__hosted_detected__flags_the_sign_in_for_the_closing_block(
    monkeypatch,
):
    """The CLI closes the run itself, so the fact has to survive on the view."""
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_hosted_mcp_server",
        lambda **kwargs: "https://dev.comet.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")
    args = _make_args()

    install.setup_mcp_server(**args)

    assert args["view"]._needs_sign_in is True


def test_setup_mcp_server__local_server__does_not_flag_a_sign_in(monkeypatch):
    """The stdio server takes its credentials at startup — nothing to sign in to."""
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")
    args = _make_args()

    install.setup_mcp_server(**args)

    assert args["view"]._needs_sign_in is False


def test_setup_mcp_server__force_local__skips_probe_and_installs_uvx(monkeypatch):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    detect_spy = mock.Mock(return_value="https://dev.comet.com/opik/api/v1/mcp")
    monkeypatch.setattr(install.mcp_detection, "detect_hosted_mcp_server", detect_spy)
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args(force_local_server=True))

    detect_spy.assert_not_called()
    install_spy.assert_called_once()
    server_spec = install_spy.call_args.args[0]
    assert isinstance(server_spec, spec.StdioServerSpec)


def test_setup_mcp_server__open_source_opik_serves_it__installs_it_without_sign_in(
    monkeypatch,
):
    hosted_probe = mock.Mock(return_value="https://never.example/opik/api/v1/mcp")
    monkeypatch.setattr(install.mcp_detection, "detect_hosted_mcp_server", hosted_probe)
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_open_source_mcp_server",
        lambda **kwargs: "http://localhost:5173/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")
    args = _make_args(
        api_key=None,
        workspace="default",
        base_url="http://localhost:5173/",
        api_url="http://localhost:5173/api/",
        use_local=True,
    )

    install.setup_mcp_server(**args)

    hosted_probe.assert_not_called()
    server_spec = install_spy.call_args.args[0]
    assert server_spec == spec.RemoteServerSpec(
        url="http://localhost:5173/api/v1/mcp", needs_sign_in=False
    )
    assert args["view"]._needs_sign_in is False
    assert "no sign-in" in args["view"].said


def test_setup_mcp_server__open_server__next_steps_ask_for_no_sign_in(monkeypatch):
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_open_source_mcp_server",
        lambda **kwargs: "http://localhost:5173/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    report = install.setup_mcp_server(
        **_make_args(api_key=None, api_url="http://localhost:5173/api/", use_local=True)
    )

    assert report.registered == ("cursor",)
    assert "sign in" not in " ".join(report.next_steps)


def test_setup_mcp_server__comet_on_localhost__keeps_its_hosted_server(monkeypatch):
    """A port-forwarded Comet has a localhost address and still asks for a sign-in."""
    mcp_url = "http://localhost:8080/opik/api/v1/mcp"
    monkeypatch.setattr(
        install.mcp_detection, "detect_hosted_mcp_server", lambda **kwargs: mcp_url
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(
        **_make_args(
            api_key=None,
            base_url="http://localhost:8080/",
            api_url="http://localhost:8080/opik/api/",
            use_local=True,
            self_hosted_comet=True,
        )
    )

    assert install_spy.call_args.args[0] == spec.RemoteServerSpec(url=mcp_url)


def test_setup_mcp_server__open_source_opik_under_opik_root_path__installs_it_without_sign_in(
    monkeypatch,
):
    """An `/opik` root path makes open-source Opik look like a Comet deployment."""
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_open_source_mcp_server",
        lambda **kwargs: "https://opik.example.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")
    args = _make_args(
        api_key=None,
        base_url="https://opik.example.com/",
        api_url="https://opik.example.com/opik/api/",
        self_hosted_comet=True,
    )

    install.setup_mcp_server(**args)

    assert install_spy.call_args.args[0] == spec.RemoteServerSpec(
        url="https://opik.example.com/opik/api/v1/mcp", needs_sign_in=False
    )
    assert args["view"]._needs_sign_in is False
    assert args["view"].plans == [("Open-source Opik", "Hosted server, no sign-in")]


def test_setup_mcp_server__open_source_opik_without_it__installs_the_local_server(
    monkeypatch,
):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(
        **_make_args(
            api_key=None,
            workspace="default",
            base_url="http://localhost:5173/",
            api_url="http://localhost:5173/api/",
            use_local=True,
        )
    )

    server_spec = install_spy.call_args.args[0]
    assert isinstance(server_spec, spec.StdioServerSpec)
    assert server_spec.env["OPIK_URL"] == "http://localhost:5173/api/"


def test_setup_mcp_server__hosted_detected__no_uvx_still_installs(monkeypatch):
    """The remote path has no `uvx` prerequisite, unlike the local fallback."""
    monkeypatch.setattr(install.shutil, "which", lambda name: None)
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_hosted_mcp_server",
        lambda **kwargs: "https://dev.comet.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    install_spy.assert_called_once()


class TestExplicitHosts:
    """`--host` is what makes the command usable from CI, Docker, or an agent."""

    def test_setup_mcp_server__host_keys__installs_without_detection_or_prompt(
        self, monkeypatch
    ):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        install_spy = mock.Mock(
            return_value=targets.InstallResult("Codex", True, "Added")
        )
        # Undetected on purpose: naming a host is the caller stating a fact, and a
        # fresh CI image or Dockerfile will not have the host installed yet.
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("codex", False, install_spy)]
        )
        monkeypatch.setattr(
            "builtins.input", mock.Mock(side_effect=AssertionError("must not prompt"))
        )

        install.setup_mcp_server(**_make_args(), host_keys=["codex"])

        install_spy.assert_called_once()

    def test_setup_mcp_server__several_host_keys__installs_each(self, monkeypatch):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        codex_spy = mock.Mock(
            return_value=targets.InstallResult("Codex", True, "Added")
        )
        cursor_spy = mock.Mock(
            return_value=targets.InstallResult("Cursor", True, "Added")
        )
        monkeypatch.setattr(
            targets,
            "HOST_TARGETS",
            [_target("codex", False, codex_spy), _target("cursor", False, cursor_spy)],
        )

        install.setup_mcp_server(**_make_args(), host_keys=["codex", "cursor"])

        codex_spy.assert_called_once()
        cursor_spy.assert_called_once()

    def test_setup_mcp_server__unknown_host_key__installs_nothing(self, monkeypatch):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        install_spy = mock.Mock()
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, install_spy)]
        )

        install.setup_mcp_server(**(args := _make_args()), host_keys=["emacs"])

        install_spy.assert_not_called()
        assert "Known clients" in args["view"].said


class TestAssumeConfirmed:
    def test_setup_mcp_server__assume_confirmed__installs_detected_without_asking(
        self, monkeypatch
    ):
        """The caller already showed a prompt naming these hosts; don't ask twice."""
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        install_spy = mock.Mock(
            return_value=targets.InstallResult("Cursor", True, "Added")
        )
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, install_spy)]
        )
        monkeypatch.setattr(
            "builtins.input", mock.Mock(side_effect=AssertionError("must not prompt"))
        )

        install.setup_mcp_server(**_make_args(), assume_confirmed=True)

        install_spy.assert_called_once()

    def test_setup_mcp_server__assume_confirmed__still_skips_when_nothing_detected(
        self, monkeypatch
    ):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        install_spy = mock.Mock()
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", False, install_spy)]
        )

        install.setup_mcp_server(**_make_args(), assume_confirmed=True)

        install_spy.assert_not_called()


class TestVerification:
    def test_setup_mcp_server__install_succeeds__verifies_and_reports(
        self, monkeypatch, verify
    ):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            targets,
            "HOST_TARGETS",
            [
                _target(
                    "cursor",
                    True,
                    mock.Mock(
                        return_value=targets.InstallResult("Cursor", True, "Added")
                    ),
                )
            ],
        )

        install.setup_mcp_server(**(args := _make_args()), assume_confirmed=True)

        verify.assert_called_once()
        view = args["view"]
        assert view.verifications == [(True, "connected to workspace ws")]

    def test_setup_mcp_server__verification_fails__warns_instead_of_claiming_success(
        self, monkeypatch, verify
    ):
        verify.return_value = verification.VerificationResult(
            False, "Opik rejected the credentials written to your host config"
        )
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            targets,
            "HOST_TARGETS",
            [
                _target(
                    "cursor",
                    True,
                    mock.Mock(
                        return_value=targets.InstallResult("Cursor", True, "Added")
                    ),
                )
            ],
        )

        install.setup_mcp_server(**(args := _make_args()), assume_confirmed=True)

        view = args["view"]
        assert view.verifications[0][0] is False

    def test_setup_mcp_server__every_host_failed__does_not_verify(
        self, monkeypatch, verify
    ):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            targets,
            "HOST_TARGETS",
            [
                _target(
                    "cursor",
                    True,
                    mock.Mock(
                        return_value=targets.InstallResult("Cursor", False, "nope")
                    ),
                )
            ],
        )

        install.setup_mcp_server(**_make_args(), assume_confirmed=True)

        verify.assert_not_called()

    def test_verify__remote_spec__probes_the_hosted_endpoint(self, monkeypatch):
        hosted_spy = mock.Mock(
            return_value=verification.VerificationResult(True, "reachable")
        )
        monkeypatch.setattr(verification, "verify_hosted_endpoint", hosted_spy)

        _REAL_VERIFY(
            server_spec=spec.RemoteServerSpec(url="https://c.example/opik/api/v1/mcp"),
            api_key="key",
            workspace="ws",
            api_url="https://c.example/opik/api/",
            check_tls_certificate=True,
        )

        assert hosted_spy.call_args.kwargs["mcp_url"] == (
            "https://c.example/opik/api/v1/mcp"
        )

    def test_verify__remote_spec_without_sign_in__probes_the_open_endpoint(
        self, monkeypatch
    ):
        open_spy = mock.Mock(
            return_value=verification.VerificationResult(True, "reachable")
        )
        hosted_spy = mock.Mock()
        monkeypatch.setattr(verification, "verify_open_endpoint", open_spy)
        monkeypatch.setattr(verification, "verify_hosted_endpoint", hosted_spy)

        _REAL_VERIFY(
            server_spec=spec.RemoteServerSpec(
                url="http://localhost:5173/api/v1/mcp", needs_sign_in=False
            ),
            api_key=None,
            workspace="default",
            api_url="http://localhost:5173/api/",
            check_tls_certificate=True,
        )

        assert (
            open_spy.call_args.kwargs["mcp_url"] == "http://localhost:5173/api/v1/mcp"
        )
        hosted_spy.assert_not_called()

    def test_verify__stdio_spec__exercises_the_credentials(self, monkeypatch):
        local_spy = mock.Mock(
            return_value=verification.VerificationResult(True, "connected")
        )
        monkeypatch.setattr(verification, "verify_local_credentials", local_spy)

        _REAL_VERIFY(
            server_spec=spec.StdioServerSpec(
                command="/usr/bin/uvx", args=["opik-mcp"], env={}
            ),
            api_key="key",
            workspace="ws",
            api_url="https://c.example/opik/api/",
            check_tls_certificate=True,
        )

        assert local_spy.call_args.kwargs["api_key"] == "key"
        assert local_spy.call_args.kwargs["workspace"] == "ws"


class TestWorkspaceAmbiguity:
    def _args(self, **overrides):
        args = dict(
            api_key="key",
            workspace="default",
            base_url="https://www.comet.com/",
            use_local=False,
            check_tls_certificate=True,
        )
        args.update(overrides)
        return args

    def test_workspace_ambiguity__default_workspace_many_available__refuses(
        self, monkeypatch
    ):
        monkeypatch.setattr(
            install.mcp_verification, "list_workspaces", lambda **k: ["acme", "beta"]
        )

        message = _REAL_WORKSPACE_AMBIGUITY(**self._args())

        assert message is not None
        assert "acme" in message and "beta" in message
        # Names how to set the workspace, not "run `opik configure`": this fires
        # from inside `opik configure` too, where that instruction is a loop.
        assert "OPIK_WORKSPACE" in message

    def test_workspace_ambiguity__named_workspace__is_fine(self, monkeypatch):
        list_spy = mock.Mock()
        monkeypatch.setattr(install.mcp_verification, "list_workspaces", list_spy)

        assert _REAL_WORKSPACE_AMBIGUITY(**self._args(workspace="acme")) is None
        list_spy.assert_not_called()

    def test_workspace_ambiguity__single_workspace__is_fine(self, monkeypatch):
        monkeypatch.setattr(
            install.mcp_verification, "list_workspaces", lambda **k: ["acme"]
        )
        assert _REAL_WORKSPACE_AMBIGUITY(**self._args()) is None

    def test_workspace_ambiguity__lookup_failed__does_not_block(self, monkeypatch):
        """Block on positive evidence of ambiguity only, never on a failed lookup."""
        monkeypatch.setattr(
            install.mcp_verification, "list_workspaces", lambda **k: None
        )
        assert _REAL_WORKSPACE_AMBIGUITY(**self._args()) is None

    def test_workspace_ambiguity__local_deployment__is_fine(self, monkeypatch):
        list_spy = mock.Mock()
        monkeypatch.setattr(install.mcp_verification, "list_workspaces", list_spy)

        assert _REAL_WORKSPACE_AMBIGUITY(**self._args(use_local=True)) is None
        list_spy.assert_not_called()

    def test_workspace_ambiguity__no_api_key__is_fine(self, monkeypatch):
        list_spy = mock.Mock()
        monkeypatch.setattr(install.mcp_verification, "list_workspaces", list_spy)

        assert _REAL_WORKSPACE_AMBIGUITY(**self._args(api_key=None)) is None
        list_spy.assert_not_called()

    def test_setup_mcp_server__ambiguous_workspace__installs_nothing(self, monkeypatch):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            install, "_workspace_ambiguity", lambda **k: "pick a workspace first"
        )
        install_spy = mock.Mock()
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, install_spy)]
        )

        install.setup_mcp_server(**(args := _make_args()), assume_confirmed=True)

        install_spy.assert_not_called()
        warned = args["view"].said
        assert "pick a workspace first" in warned

    def test_setup_mcp_server__ambiguous_workspace_but_hosted_server__installs_it(
        self, monkeypatch
    ):
        """The hosted server is not told a workspace: it is picked at sign-in."""
        monkeypatch.setattr(
            install.mcp_detection,
            "detect_hosted_mcp_server",
            lambda **kwargs: "https://comet.acme.com/opik/api/v1/mcp",
        )
        monkeypatch.setattr(
            install, "_workspace_ambiguity", lambda **k: "pick a workspace first"
        )
        install_spy = mock.Mock(
            return_value=targets.InstallResult("Cursor", True, "Added")
        )
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, install_spy)]
        )

        install.setup_mcp_server(**_make_args(), assume_confirmed=True)

        install_spy.assert_called_once()
        assert isinstance(install_spy.call_args.args[0], spec.RemoteServerSpec)


class TestUvHint:
    def test_uv_install_hint__names_the_command_to_run(self, monkeypatch):
        monkeypatch.setattr(install.sys, "platform", "darwin")
        hint = install._uv_install_hint()
        assert "curl -LsSf https://astral.sh/uv/install.sh | sh" in hint

    def test_uv_install_hint__windows__uses_powershell(self, monkeypatch):
        monkeypatch.setattr(install.sys, "platform", "win32")
        hint = install._uv_install_hint()
        assert "powershell" in hint
        assert "install.ps1" in hint

    def test_setup_mcp_server__uvx_missing__logs_the_install_command(self, monkeypatch):
        monkeypatch.setattr(install.shutil, "which", lambda name: None)
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, mock.Mock())]
        )

        install.setup_mcp_server(**(args := _make_args()))

        warned = args["view"].said
        assert "astral.sh/uv/install" in warned


def test_setup_mcp_server__no_host__manual_instructions_mention_the_host_flag(
    monkeypatch,
):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    monkeypatch.setattr(
        targets, "HOST_TARGETS", [_target("cursor", False, mock.Mock())]
    )

    install.setup_mcp_server(**(args := _make_args()))

    logged = args["view"].said
    assert "--ai-client" in logged


class TestPlanLabels:
    """The plan block answers "which Opik, over what, into which files?"."""

    def test_deployment_label__cloud_names_the_workspace(self):
        assert install._deployment_label(False, False, "acme-ai") == (
            "Opik Cloud · workspace acme-ai"
        )

    def test_deployment_label__self_hosted_comet(self):
        assert "Self-hosted Comet" in install._deployment_label(False, True, "acme-ai")

    def test_deployment_label__open_source_under_opik_root_path__names_open_source(
        self,
    ):
        assert install._deployment_label(False, True, None, open_source=True) == (
            "Open-source Opik"
        )

    def test_deployment_label__local_needs_no_workspace(self):
        assert install._deployment_label(True, False, None) == "Local Opik"

    def test_transport_label__hosted_mentions_browser_sign_in(self):
        label = install._transport_label(spec.RemoteServerSpec(url="https://x/v1/mcp"))
        assert "browser sign-in" in label

    def test_transport_label__local_mentions_where_credentials_go(self):
        label = install._transport_label(
            spec.StdioServerSpec(command="uvx", args=["opik-mcp"], env={})
        )
        assert "uvx" in label and "host config" in label

    def test_setup_mcp_server__plan_is_shown_before_anything_is_written(
        self, monkeypatch
    ):
        """Consent needs visibility: the plan must precede the write, not follow it."""
        order = []
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")

        def record_install(server_spec):
            order.append("write")
            return targets.InstallResult("Cursor", True, "Added", "Added")

        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("cursor", True, record_install)]
        )
        args = _make_args()
        view = args["view"]
        original_plan = view.plan

        def record_plan(*a, **k):
            order.append("plan")
            return original_plan(*a, **k)

        view.plan = record_plan

        install.setup_mcp_server(**args, assume_confirmed=True)

        assert order == ["plan", "write"]


class TestCandidateAndConfirm:
    def test_candidate_targets__explicit_keys__ignore_detection(self, monkeypatch):
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("codex", False, mock.Mock())]
        )

        assert [t.key for t in install._candidate_targets(["codex"])] == ["codex"]

    def test_candidate_targets__unknown_key__is_dropped(self, monkeypatch):
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("codex", True, mock.Mock())]
        )

        assert install._candidate_targets(["emacs"]) == []

    def test_candidate_targets__no_keys__uses_detection(self, monkeypatch):
        monkeypatch.setattr(
            targets,
            "HOST_TARGETS",
            [
                _target("codex", True, mock.Mock()),
                _target("cursor", False, mock.Mock()),
            ],
        )

        assert [t.key for t in install._candidate_targets(None)] == ["codex"]

    def test_confirm_targets__explicit_keys__do_not_prompt(self, monkeypatch):
        monkeypatch.setattr(
            "builtins.input", mock.Mock(side_effect=AssertionError("must not prompt"))
        )
        candidates = [_target("codex", True, mock.Mock())]

        assert (
            install._confirm_targets(
                candidates, ["codex"], False, RecordingView()
            ).targets
            == candidates
        )

    def test_confirm_targets__assume_confirmed__does_not_prompt(self, monkeypatch):
        monkeypatch.setattr(
            "builtins.input", mock.Mock(side_effect=AssertionError("must not prompt"))
        )
        candidates = [_target("codex", True, mock.Mock())]

        assert (
            install._confirm_targets(candidates, None, True, RecordingView()).targets
            == candidates
        )

    def test_confirm_targets__interactive__asks(self, monkeypatch):
        candidates = [_target("codex", True, mock.Mock())]
        view = RecordingView()
        view.host_choice = []

        assert install._confirm_targets(candidates, None, False, view).targets == []
        assert view.choose_calls


class TestTerminalRequired:
    """Outside a session, an explicit request is what authorises the write.

    Registering the server edits configuration files owned by other tools, so an
    unflagged run does nothing. But a coding agent asked to set Opik up has no tty
    and a live instruction, and naming a client — or passing `--install-mcp`, which
    arrives as `assume_confirmed` — is how it says so.
    """

    def test_setup_mcp_server__no_terminal__installs_nothing(self, monkeypatch):
        monkeypatch.setattr(
            install.interactive_helpers, "is_interactive", lambda: False
        )
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            "builtins.input", mock.Mock(side_effect=AssertionError("must not prompt"))
        )
        install_spy = mock.Mock()
        monkeypatch.setattr(
            install.mcp_targets,
            "detected_targets",
            lambda: [_target("cursor", True, install_spy)],
        )
        view = RecordingView()

        result = install.setup_mcp_server(
            api_key="k",
            workspace="ws",
            base_url="https://x/opik",
            api_url="https://x/opik/api",
            use_local=False,
            self_hosted_comet=False,
            view=view,
        )

        assert result == install.NOTHING_INSTALLED
        install_spy.assert_not_called()
        assert view.skips, "the user is told why nothing happened"

    def test_setup_mcp_server__no_terminal_with_client__installs(self, monkeypatch):
        """The agent path: no tty, but a named client says what was asked for."""
        monkeypatch.setattr(
            install.interactive_helpers, "is_interactive", lambda: False
        )
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        install_spy = mock.Mock()
        monkeypatch.setattr(
            install.mcp_targets,
            "find_target",
            lambda key: _target("cursor", True, install_spy),
        )

        result = install.setup_mcp_server(
            api_key="k",
            workspace="ws",
            base_url="https://x/opik",
            api_url="https://x/opik/api",
            use_local=False,
            self_hosted_comet=False,
            host_keys=["cursor"],
            view=RecordingView(),
        )

        assert result.registered == ("cursor",)
        install_spy.assert_called_once()

    def test_confirm_targets__terminal__still_asks(self, monkeypatch):
        monkeypatch.setattr(install.interactive_helpers, "is_interactive", lambda: True)
        candidates = [_target("cursor", True, mock.Mock())]
        view = RecordingView()
        view.host_choice = []

        assert install._confirm_targets(candidates, None, False, view).targets == []
        assert view.choose_calls


def _stale_install(monkeypatch, version="0.2.12"):
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    monkeypatch.setattr(install.uv_tool, "installed_version", lambda: version)
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    return install_spy


def test_setup_mcp_server__stale_tool_install__is_removed_without_asking(monkeypatch):
    """A stale tool install is removed without asking: it pins an old opik-mcp."""
    _stale_install(monkeypatch)
    uninstall = mock.Mock(return_value=(True, "removed"))
    monkeypatch.setattr(install.uv_tool, "uninstall", uninstall)
    asked = mock.Mock(return_value="y")
    monkeypatch.setattr("builtins.input", asked)

    args = _make_args()
    report = install.setup_mcp_server(**args)

    uninstall.assert_called_once()
    # Nothing the user was shown mentions the tool install — a guard on what is
    # actually on screen, rather than on one helper not being called, which went
    # on passing after that helper stopped being what would have asked.
    prompts = " ".join(str(call.args[0]) for call in asked.call_args_list)
    assert "uv tool" not in prompts
    assert "opik-mcp" not in prompts
    assert report.stale_tool == "removed"


def test_setup_mcp_server__stale_tool_removed__says_what_it_removed(monkeypatch):
    """The removal says which version went and how to put it back."""
    _stale_install(monkeypatch)
    monkeypatch.setattr(install.uv_tool, "uninstall", lambda: (True, "removed"))
    monkeypatch.setattr("builtins.input", lambda message: "y")

    args = _make_args()
    install.setup_mcp_server(**args)

    said = " ".join(args["view"].notes)
    assert "Removed opik-mcp 0.2.12" in said
    assert "uv tool install opik-mcp==0.2.12" in said


def test_setup_mcp_server__stale_tool_cannot_be_removed__says_so(monkeypatch):
    """Loud on failure: the server really will keep starting the old version."""
    _stale_install(monkeypatch)
    monkeypatch.setattr(install.uv_tool, "uninstall", lambda: (False, "uv exploded"))
    monkeypatch.setattr("builtins.input", lambda message: "y")

    args = _make_args()
    report = install.setup_mcp_server(**args)

    assert report.stale_tool == "removal_failed"
    assert any(
        "uv tool uninstall opik-mcp" in problem for problem in args["view"].problems
    )


def test_setup_mcp_server__stale_tool_install__headless__is_still_removed(monkeypatch):
    """There is no question left to need a terminal for."""
    _stale_install(monkeypatch)
    uninstall = mock.Mock(return_value=(True, "removed"))
    monkeypatch.setattr(install.uv_tool, "uninstall", uninstall)
    monkeypatch.setattr(install.interactive_helpers, "is_interactive", lambda: False)

    install.setup_mcp_server(**_make_args(host_keys=["cursor"]))

    uninstall.assert_called_once()


def test_setup_mcp_server__stale_install_removed_before_the_prefetch(
    monkeypatch, prefetch_run
):
    # Warming the cache while the install is still there warms an environment the
    # client would never reach.
    _stale_install(monkeypatch)
    order = []
    monkeypatch.setattr(
        install.uv_tool,
        "uninstall",
        lambda: (order.append("uninstall"), (True, "removed"))[1],
    )
    prefetch_run.side_effect = lambda *a, **k: (
        order.append("prefetch"),
        subprocess.CompletedProcess([], 0, "", ""),
    )[1]
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**_make_args())

    assert order == ["uninstall", "prefetch"]


def test_setup_mcp_server__no_tool_install__nothing_to_remove(monkeypatch):
    _stale_install(monkeypatch, version=None)
    uninstall = mock.Mock()
    monkeypatch.setattr(install.uv_tool, "uninstall", uninstall)
    monkeypatch.setattr("builtins.input", lambda message: "y")

    report = install.setup_mcp_server(**_make_args())

    uninstall.assert_not_called()
    assert report.stale_tool == "absent"


class TestClientNotListed:
    """ "My AI client is not listed" has to end in something actionable.

    Without it, a client Opik cannot detect was a silent decline — the user had
    no way out and the funnel counted them as a refusal.
    """

    def _run(self, monkeypatch, choice):
        monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
        monkeypatch.setattr(
            install.mcp_targets,
            "detected_targets",
            lambda: [_target("cursor", True, mock.Mock())],
        )
        args = _make_args()
        args["view"].host_choice = choice
        return install.setup_mcp_server(**args), args["view"]

    def test_not_listed__shows_the_manual_config_and_the_docs_link(self, monkeypatch):
        _, view = self._run(monkeypatch, [mcp_view.MANUAL_SETUP])

        said = " ".join(view.problems)
        assert "mcpServers" in said, "the block to paste"
        assert install.MCP_DOCS_URL in said, "where the per-client instructions are"

    def test_not_listed__installs_nothing_and_reports_declined(self, monkeypatch):
        report, _ = self._run(monkeypatch, [mcp_view.MANUAL_SETUP])

        assert report.registered == ()
        assert report.declined is True

    def test_not_listed__is_reported_apart_from_a_plain_decline(self, monkeypatch):
        """Both register nothing, but only one says the detected list is wrong.

        Which matters past the server: the skill pack follows the registered
        clients and otherwise falls back to every detected one, so without this
        "none of these is mine" put the pack in all of them.
        """
        not_listed, _ = self._run(monkeypatch, [mcp_view.MANUAL_SETUP])
        skipped, _ = self._run(monkeypatch, [])

        assert not_listed.manual is True
        assert skipped.manual is False

    def test_plain_skip__stays_quiet(self, monkeypatch):
        """Nothing to paste when the user simply said no."""
        _, view = self._run(monkeypatch, [])

        assert view.problems == []
        assert view.skips, "still says the step was skipped"


class TestAFailedSignInIsWhereTheRunEnds:
    """Verification only proves the hosted server is reachable, which it is
    without a sign-in — so a run with a failed sign-in must not end on "done"."""

    @staticmethod
    def _run(monkeypatch, verify):
        monkeypatch.setattr(
            install.mcp_detection,
            "detect_hosted_mcp_server",
            lambda **kwargs: "https://dev.comet.com/opik/api/v1/mcp",
        )
        install_spy = mock.Mock(
            return_value=targets.InstallResult(
                "Claude Code",
                True,
                "Added",
                sign_in_attempted=True,
                sign_in_failed=True,
            )
        )
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("claude-code", True, install_spy)]
        )
        monkeypatch.setattr("builtins.input", lambda message: "y")
        args = _make_args()
        order = []
        view = args["view"]
        original = view.sign_in_failed
        view.sign_in_failed = lambda names: (order.append("sign-in"), original(names))
        verify.side_effect = lambda **kwargs: (
            order.append("verify"),
            verification.VerificationResult(True, "reachable"),
        )[1]

        report = install.setup_mcp_server(**args)
        return report, view, order

    def test_the_view_is_told_before_verification(self, monkeypatch, verify):
        """So nothing that goes wrong while verifying can swallow the command."""
        report, view, order = self._run(monkeypatch, verify)

        assert order == ["sign-in", "verify"]
        assert view._sign_in_failed == ("Claude Code",)
        assert report.sign_in == "failed"


def test_setup_mcp_server__no_api_key_and_no_hosted_server__installs_nothing(
    monkeypatch,
):
    """A local server for Opik Cloud would start with no credentials at all."""
    monkeypatch.setattr(install.shutil, "which", lambda name: "/usr/bin/uvx")
    install_spy = mock.Mock()
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])

    report = install.setup_mcp_server(**(args := _make_args(api_key=None)))

    install_spy.assert_not_called()
    assert report.registered == ()
    assert "no API key" in args["view"].said


def test_setup_mcp_server__no_api_key__does_not_name_a_workspace(monkeypatch):
    """Signed in with OAuth, the workspace is whichever the user picks then."""
    monkeypatch.setattr(
        install.mcp_detection,
        "detect_hosted_mcp_server",
        lambda **kwargs: "https://www.comet.com/opik/api/v1/mcp",
    )
    install_spy = mock.Mock(return_value=targets.InstallResult("Cursor", True, "Added"))
    monkeypatch.setattr(targets, "HOST_TARGETS", [_target("cursor", True, install_spy)])
    monkeypatch.setattr("builtins.input", lambda message: "y")

    install.setup_mcp_server(**(args := _make_args(api_key=None, workspace="default")))

    assert args["view"].plans[0][0] == "Opik Cloud"


class TestTheSignInIsItsOwnStep:
    """Registered under a spinner, then the terminal handed over for the sign-in."""

    @staticmethod
    def _run(monkeypatch, returncode):
        monkeypatch.setattr(
            install.mcp_detection,
            "detect_hosted_mcp_server",
            lambda **kwargs: "https://www.comet.com/opik/api/v1/mcp",
        )
        install_spy = mock.Mock(
            return_value=targets.InstallResult("Claude Code", True, "Added")
        )
        monkeypatch.setattr(
            targets, "HOST_TARGETS", [_target("claude-code", True, install_spy)]
        )
        monkeypatch.setattr(
            targets, "sign_in_command", lambda key, spec: ["claude", "mcp", "login"]
        )
        monkeypatch.setattr("builtins.input", lambda message: "y")
        args = _make_args()
        args["view"].sign_in_returncode = returncode
        report = install.setup_mcp_server(**args)
        return report, args["view"]

    def test_the_install_runs_under_a_spinner_before_the_sign_in(self, monkeypatch):
        _, view = self._run(monkeypatch, returncode=0)

        assert "Adding Opik MCP to claude-code" in view.steps
        assert view.sign_ins == [("claude-code", ["claude", "mcp", "login"])]

    def test_a_sign_in_that_worked__is_reported_as_succeeded(self, monkeypatch):
        report, _ = self._run(monkeypatch, returncode=0)

        assert report.sign_in == "succeeded"

    def test_a_sign_in_that_failed__is_reported_as_failed(self, monkeypatch):
        report, view = self._run(monkeypatch, returncode=1)

        assert report.sign_in == "failed"
        assert view._sign_in_failed == ("Claude Code",)


class TestTheNextStepsComeFromTheResults:
    """What a run without a terminal ends on is decided where the results are."""

    def test_a_sign_in_that_did_not_finish__is_named(self, monkeypatch):
        monkeypatch.setattr(
            install.mcp_detection,
            "detect_hosted_mcp_server",
            lambda **kwargs: "https://www.comet.com/opik/api/v1/mcp",
        )
        result = targets.InstallResult(
            "Codex", True, "Added", sign_in_attempted=True, sign_in_failed=True
        )
        codex = _target("codex", True, mock.Mock(return_value=result))
        codex.sign_in_command = "codex mcp login opik-mcp"
        codex.status_command = "codex mcp list"
        monkeypatch.setattr(targets, "HOST_TARGETS", [codex])

        report = install.setup_mcp_server(**_make_args(host_keys=["codex"]))

        assert report.next_steps == (
            "codex: the sign-in did not finish. Sign in with "
            "`codex mcp login opik-mcp`, then check with `codex mcp list`.",
        )
