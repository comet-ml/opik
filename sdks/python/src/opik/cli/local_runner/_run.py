"""Shared CLI session runner for connect and endpoint commands."""

import logging
from typing import List, Optional

import click
import httpx
import sentry_sdk

from opik import Opik
from opik.error_tracking import sentry_scope
from opik.rest_api.core.api_error import ApiError
from opik.runner.tui import RunnerTUI

from . import error_view, pairing, preflight

LOGGER = logging.getLogger(__name__)


def _raise_runtime_error(header: str, reason: str, client: Opik) -> None:
    """Translate a runtime CLI failure into the shared config-error block.

    Lives here (not in error_view) because the data-collection side is _run's
    job: it reads from the client config and decides what reason text to show.
    """
    raise error_view.build_config_error_block(
        header,
        reason=reason,
        workspace=client.config.workspace,
        base_url=client.config.url_override,
        config_file_exists=client.config.config_file_exists,
    )


def _capture_cli_error(
    exception: Exception, error_type: str, **details: object
) -> None:
    with sentry_scope.reporting_scope() as can_report:
        if not can_report:
            return
        sentry_sdk.set_tag("error_type", error_type)
        context = {k: v for k, v in details.items() if v is not None}
        cause = exception.__cause__ or exception.__context__
        if cause is not None:
            context["caused_by"] = type(cause).__name__
            if hasattr(cause, "status_code"):
                context["caused_by_status_code"] = cause.status_code
        sentry_sdk.set_context("cli_error", context)
        sentry_sdk.capture_exception(exception)


def run_cli_session(
    ctx: click.Context,
    project_name: str,
    name: Optional[str],
    runner_type: pairing.RunnerType,
    command: Optional[List[str]] = None,
    watch: Optional[bool] = None,
    headless: bool = False,
    workspace: Optional[str] = None,
    non_interactive: bool = False,
) -> None:
    api_key = ctx.obj.get("api_key") if ctx.obj else None

    # Auto-launch `opik configure` before constructing the client so the
    # client picks up the freshly-written settings.
    preflight.maybe_auto_configure(api_key, non_interactive, headless)

    client = Opik(
        project_name=project_name,
        api_key=api_key,
        workspace=workspace,
        _show_misconfiguration_message=False,
    )
    api = client.rest_client

    # Set on Opik's isolation scope, which every Opik report enters, so reports from
    # background threads (heartbeat, bridge-poll) carry it too. Safe because the CLI
    # process runs one command and exits.
    with sentry_scope.reporting_scope() as can_report:
        if can_report:
            sentry_sdk.set_tag("cli_command", f"opik-{runner_type.value}")

    # Prompt before the Live TUI takes over the terminal — click.confirm and
    # Rich Live can't safely share stdout.
    create_if_missing, project_known_missing = preflight.should_create_project(
        api, project_name, client.config.workspace, headless
    )

    tui = RunnerTUI()

    try:
        runner_name = pairing.generate_runner_name(name)
        tui.start()
        tui.print_banner(
            project_name,
            url=client.config.url_override,
            workspace=client.config.workspace,
        )

        if headless:
            result = pairing.run_headless(
                api=api,
                project_name=project_name,
                runner_name=runner_name,
                runner_type=runner_type,
                create_if_missing=create_if_missing,
                project_known_missing=project_known_missing,
                workspace=client.config.workspace,
                base_url=client.config.url_override,
                config_file_exists=client.config.config_file_exists,
            )
            # `run_pairing` shows the "connected" panel via the FE poll loop;
            # headless has no poll loop so we surface the destination URL here so
            # the user (and Ollie) can see what they attached to.
            project_url = pairing.post_pairing_url(
                runner_type=runner_type,
                base_url=client.config.url_override,
                project_id=result.project_id,
                workspace=client.config.workspace,
            )
            tui.pairing_completed(project_url=project_url)
        else:
            result = pairing.run_pairing(
                api=api,
                project_name=project_name,
                runner_name=runner_name,
                runner_type=runner_type,
                base_url=client.config.url_override,
                workspace=client.config.workspace,
                tui=tui,
                create_if_missing=create_if_missing,
                project_known_missing=project_known_missing,
                config_file_exists=client.config.config_file_exists,
            )

        if not client.config.config_file_exists:
            try:
                client.config.save_to_file()
                LOGGER.info(
                    "Configuration saved to file: %s",
                    client.config.config_file_fullpath,
                )
            except OSError:
                LOGGER.warning("Failed to save config file", exc_info=True)

        pairing.launch_supervisor(
            result,
            api,
            tui,
            runner_type=runner_type,
            command=command,
            watch=watch,
            workspace=client.config.workspace,
        )
    except KeyboardInterrupt:
        raise SystemExit(130)
    except click.ClickException as e:
        _capture_cli_error(e, error_type="ClickException", message=e.format_message())
        raise
    except ApiError as e:
        _capture_cli_error(
            e,
            error_type="ApiError",
            message=str(e.body) if e.body else None,
            status_code=e.status_code,
        )
        reason = str(e.body) if e.body else f"HTTP {e.status_code}"
        _raise_runtime_error("Opik API request failed", reason, client)
    except httpx.ConnectError as e:
        _capture_cli_error(
            e,
            error_type="ConnectError",
            message=str(e),
            url=client.config.url_override,
        )
        _raise_runtime_error(
            "Could not connect to Opik backend",
            "check that the backend is running",
            client,
        )
    except OSError as e:
        _capture_cli_error(e, error_type="OSError", message=str(e))
        cmd_name = command[0] if command else "unknown"
        click.echo(f"Error: Could not execute command '{cmd_name}': {e}")
        raise SystemExit(1)
    except Exception as e:
        _capture_cli_error(e, error_type=type(e).__name__, message=str(e))
        raise
    finally:
        tui.stop()
        client.end()
