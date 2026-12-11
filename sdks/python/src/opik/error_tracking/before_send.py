import re
from typing import Any, Optional
from .error_filtering import sentry_filter_chain
from .types import Event, Hint
from .. import environment, environment_details

# ApiError's text starts with every response header, cookies included. A text cut
# short before "status_code" loses everything after "headers: {".
_API_ERROR_HEADERS = re.compile(
    r"headers: \{.*?(?:\}, (?=status_code: )|\Z)", re.DOTALL
)


def callback(event: Event, hint: Hint) -> Optional[Event]:
    """
    Used to filter events and provide them with extra details that could not
    be collected during Sentry client initialization.
    """

    is_valid = sentry_filter_chain.validate(event, hint)

    if not is_valid:
        return None

    _try_add_fingerprint(event)

    try:
        _add_extra_details(event)
        # Exception texts, log messages and breadcrumbs can all carry an ApiError.
        event = _remove_api_error_headers(event)
    except Exception:
        return None

    return event


def _remove_api_error_headers(value: Any) -> Any:
    if isinstance(value, str):
        return _API_ERROR_HEADERS.sub("", value)
    if isinstance(value, dict):
        return {key: _remove_api_error_headers(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_remove_api_error_headers(item) for item in value]
    return value


def _add_extra_details(event: Event) -> None:
    if "user" in event:
        event["user"]["id"] = environment.get_user_identifier()
    else:
        event["user"] = {"id": environment.get_user_identifier()}

    opik_sdk_context = environment_details.collect_context_once()
    tags = environment_details.collect_tags_once()

    # Written to the event: the scope has already been applied to it by this point.
    event["contexts"]["opik-sdk-context"] = opik_sdk_context
    event["tags"] = {**event.get("tags", {}), **tags}

    # Put into event all the information that depends on
    # configuration which might be set AFTER opik is imported.


def _try_add_fingerprint(event: Event) -> None:
    try:
        if not (
            "extra" in event
            and "error_tracking_extra" in event["extra"]
            and "fingerprint" in event["extra"]["error_tracking_extra"]
        ):
            return

        event["fingerprint"] = event["extra"]["error_tracking_extra"]["fingerprint"]
    except Exception:
        pass
