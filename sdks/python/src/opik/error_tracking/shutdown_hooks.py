import atexit
import sys
import sentry_sdk
from typing import Optional, Type, Any
from types import TracebackType

import opik.exceptions
from opik.rest_api.core import api_error


def register_flush_hook(opik_sentry_client: sentry_sdk.client.BaseClient) -> None:
    atexit.register(opik_sentry_client.flush, timeout=2.0)


def register_exception_hook(opik_sentry_client: sentry_sdk.client.BaseClient) -> None:
    original_exception_hook = sys.excepthook

    def exception_hook(
        exception_type: Type[BaseException],
        exception_value: BaseException,
        traceback: Optional[TracebackType],
    ) -> Any:
        # The host application may have initialized its own Sentry client since.
        if sentry_sdk.get_client() is opik_sentry_client and isinstance(
            exception_value, (opik.exceptions.OpikException, api_error.ApiError)
        ):
            sentry_sdk.capture_exception(error=exception_value)

        return original_exception_hook(exception_type, exception_value, traceback)

    sys.excepthook = exception_hook
