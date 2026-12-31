import logging

import sentry_sdk.integrations.logging

from . import sentry_scope

LOGGER = logging.getLogger(__name__)


class _OpikScopeHandlerMixin(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        with sentry_scope.reporting_scope() as can_report:
            if can_report:
                super().emit(record)


class _EventHandler(
    _OpikScopeHandlerMixin, sentry_sdk.integrations.logging.EventHandler
):
    pass


class _BreadcrumbHandler(
    _OpikScopeHandlerMixin, sentry_sdk.integrations.logging.BreadcrumbHandler
):
    pass


def setup_sentry_error_handlers(logger: logging.Logger) -> None:
    """
    Add the two Sentry logging handlers to send error messages with their traceback to Sentry
    for error tracking. This is safe to call even if Sentry is not setup.
    """
    # This handler sends log messages as errors to Sentry
    error_handler = _EventHandler(logging.WARNING)

    # This handler track info log message which are sent as breadcrumbs when an error happens
    breadcrumbs_handler = _BreadcrumbHandler(logging.INFO)

    # Warnings about normal usage would use up the quota of reported warnings.
    for handler in (error_handler, breadcrumbs_handler):
        handler.addFilter(
            lambda record: not getattr(record, "skip_error_tracking", False)
        )

    _add_singleton_logging_handler(logger, error_handler)
    _add_singleton_logging_handler(logger, breadcrumbs_handler)


def _add_singleton_logging_handler(
    logger: logging.Logger, handler: logging.Handler
) -> None:
    handler_type = type(handler)
    already_exists = any(
        isinstance(handler, handler_type) for handler in logger.handlers
    )
    if already_exists:
        LOGGER.debug(
            "A %s logging handler is already in the logger %s handler, skipping...",
            handler_type,
            logger,
        )
        return

    logger.addHandler(handler)
