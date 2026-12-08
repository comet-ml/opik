import functools
import logging
import random
from typing import Any, Dict

import sentry_sdk

import opik
import opik.config
import opik._logging as _logging

from . import before_send, logger_setup, sentry_scope, shutdown_hooks

LOGGER = logging.getLogger(__name__)

SESSION_REPORTING_PROBABILITY = 1.0


@functools.lru_cache
def randomized_should_enable_reporting() -> bool:
    return random.random() <= SESSION_REPORTING_PROBABILITY


@_logging.convert_exception_to_log_message(
    "Error setting up error tracker",
    logger=LOGGER,
    logging_level=logging.DEBUG,
    exc_info=True,
)
def setup_sentry_error_tracker() -> None:
    # Opik reports nothing when the host application uses Sentry itself.
    if sentry_sdk.get_client().is_active():
        LOGGER.debug("Sentry client already set up, skipping Opik error tracking")
        return

    config = opik.config.OpikConfig()

    sentry_dsn = config.sentry_dsn

    # Local variables and source lines of stack frames can hold the host application's
    # data. sentry-sdk 3 moved both settings under `data_collection`.
    frame_data_options: Dict[str, Any]
    if sentry_sdk.VERSION.startswith("2."):
        frame_data_options = {
            "include_local_variables": False,
            "include_source_context": False,
        }
    else:
        frame_data_options = {
            "data_collection": {
                "stack_frame_variables": False,
                "frame_context_lines": 0,
            }
        }

    # Not sentry_sdk.init(): that installs the client process-wide, where the host
    # application's own Sentry calls would reach it and its own init would replace it.
    opik_sentry_client = sentry_scope.set_up(
        dsn=sentry_dsn,
        integrations=[],
        default_integrations=False,
        before_send=before_send.callback,
        release=opik.__version__,
        server_name="",
        # Set explicitly, as unset ones are read from the host application's SENTRY_*
        # environment variables: Spotlight would get a copy of Opik's events, and debug
        # mode would print them in the application's output.
        environment="production",
        debug=False,
        spotlight=False,
        **frame_data_options,
    )

    root_logger = logging.getLogger("opik")
    logger_setup.setup_sentry_error_handlers(root_logger)

    shutdown_hooks.register_flush_hook(opik_sentry_client)
    shutdown_hooks.register_exception_hook()


@_logging.convert_exception_to_log_message(
    "Error while checking if Sentry is enabled",
    logger=LOGGER,
    return_on_exception=False,
    logging_level=logging.DEBUG,
    exc_info=True,
)
def enabled_in_config() -> bool:
    config = opik.config.OpikConfig()
    enabled = config.sentry_enable

    return enabled
