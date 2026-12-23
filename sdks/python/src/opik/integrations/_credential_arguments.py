"""Keeps connection options out of the call arguments an integration logs as metadata.

Span metadata is meant for model settings. Keys, tokens and similar connection
options are left out, and per-call headers keep their names with hidden values.
Only the logged copy changes: the provider receives the arguments as given, and
the caller's own dicts and lists are never modified.
"""

from typing import Any, Dict, FrozenSet, Set, Tuple

HIDDEN_VALUE = "***"

# Far deeper than any real request, and low enough to stay clear of Python's
# recursion limit. Anything below it is hidden.
_MAX_DEPTH = 100

_CREDENTIAL_NAMES: FrozenSet[str] = frozenset(
    {
        "api_key",
        "access_token",
        "auth_token",
        "authorization",
        "authorization_token",
        "client_secret",
        "domain_secrets",
        "password",
        "refresh_token",
        "secret",
    }
)
_CREDENTIAL_NAME_SUFFIXES: Tuple[str, ...] = (
    "_api_key",
    "_access_key_id",
    "_secret_access_key",
    "_secret",
    "_secret_key",
    "_password",
    "_credentials",
    "_session_token",
    "_identity_token",
    "_ad_token",
)
# Name/value pairs sent along with the request: the names are worth seeing,
# the values are not shown.
_NAME_VALUE_ARGUMENTS: FrozenSet[str] = frozenset(
    {
        "headers",
        "extra_headers",
        "extra_query",
        "http_headers",
        "additional_headers",
        "additional_query_parameters",
        "env",
    }
)
# JSON schemas of tools and structured outputs describe the user's own fields,
# which may share a name with the options above, so they are logged as given.
_SCHEMA_ARGUMENTS: FrozenSet[str] = frozenset(
    {
        "parameters",
        "input_schema",
        "schema",
        "json_schema",
        "schema_definition",
        "properties",
    }
)


def remove_credentials(arguments: Dict[str, Any]) -> Dict[str, Any]:
    return _clean_dict(arguments, ancestors={id(arguments)})


def _is_credential_name(name: str) -> bool:
    lowered = name.lower()
    return lowered in _CREDENTIAL_NAMES or lowered.endswith(_CREDENTIAL_NAME_SUFFIXES)


def _clean_dict(arguments: Dict[Any, Any], ancestors: Set[int]) -> Dict[Any, Any]:
    cleaned: Dict[Any, Any] = {}
    for name, value in arguments.items():
        if isinstance(name, str):
            lowered = name.lower()
            if lowered in _SCHEMA_ARGUMENTS:
                cleaned[name] = value
                continue
            if _is_credential_name(name):
                continue
            if lowered in _NAME_VALUE_ARGUMENTS and isinstance(value, dict):
                cleaned[name] = {key: HIDDEN_VALUE for key in value}
                continue
        cleaned[name] = _clean_value(value, ancestors)
    return cleaned


def _clean_value(value: Any, ancestors: Set[int]) -> Any:
    if not isinstance(value, (dict, list, tuple)):
        return value
    # `ancestors` holds the containers on the current path, so its size is the
    # depth, and a container that contains itself is cut where it repeats.
    if id(value) in ancestors or len(ancestors) >= _MAX_DEPTH:
        return HIDDEN_VALUE
    ancestors.add(id(value))
    try:
        if isinstance(value, dict):
            return _clean_dict(value, ancestors)
        items = [_clean_value(item, ancestors) for item in value]
        return items if isinstance(value, list) else tuple(items)
    finally:
        ancestors.discard(id(value))
