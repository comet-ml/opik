import contextlib
import logging
from typing import Any, Iterator, Optional

import sentry_sdk
import sentry_sdk.scope

LOGGER = logging.getLogger(__name__)

# Opik's client is never the global one, so it is reachable only from inside these
# scopes. The current scope is replaced too: entering an isolation scope forks the
# caller's current scope, which can hold the host application's event processors.
_isolation_scope: Optional[sentry_sdk.Scope] = None
_current_scope: Optional[sentry_sdk.Scope] = None


class _OpikSentryClient(sentry_sdk.Client):
    def capture_event(self, event: Any, hint: Any = None, scope: Any = None) -> Any:
        # The scope Sentry passes in is merged with its process-wide scope, which the
        # host application can write to: only Opik's own scope goes into the event.
        return super().capture_event(event, hint=hint, scope=_isolation_scope)


def set_up(**client_options: Any) -> sentry_sdk.Client:
    global _isolation_scope, _current_scope

    opik_sentry_client = _OpikSentryClient(**client_options)
    _isolation_scope = sentry_sdk.Scope()
    _isolation_scope.set_client(opik_sentry_client)
    _current_scope = sentry_sdk.Scope()
    _current_scope.set_client(opik_sentry_client)

    return opik_sentry_client


@contextlib.contextmanager
def reporting_scope() -> Iterator[bool]:
    # Reporting must never break the caller: an exception raised in here or in the
    # caller's reporting code, e.g. after a sentry-sdk change, only loses the report.
    entered = False
    try:
        if _isolation_scope is not None and _current_scope is not None:
            # Opik reports nothing once the host application uses Sentry: an active
            # client of its own, or event processors registered process-wide, which
            # Sentry would run on Opik's events too.
            active_client = sentry_sdk.get_client()
            host_uses_sentry = (
                active_client.is_active() and active_client is not _current_scope.client
            ) or bool(
                sentry_sdk.scope.global_event_processors
                or sentry_sdk.Scope.get_global_scope()._event_processors
            )
            if not host_uses_sentry:
                with sentry_sdk.scope.use_isolation_scope(_isolation_scope):
                    with sentry_sdk.scope.use_scope(_current_scope):
                        entered = True
                        yield True
    except Exception:
        LOGGER.debug("Failed to report to Opik's Sentry project", exc_info=True)

    if not entered:
        yield False
