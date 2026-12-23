"""Keeps connection options out of the call arguments an integration logs as metadata.

Span metadata is meant for model settings. Keys, tokens and similar connection
options are left out, and per-call headers keep their names with hidden values.
Only the logged copy changes: the provider receives the arguments as given, and
the caller's own dicts and lists are never modified.
"""

from collections import abc
from typing import Any, Dict, FrozenSet, Set, Tuple

import pydantic

from opik import jsonable_encoder

HIDDEN_VALUE = "***"

# Far deeper than any real request, and low enough to stay clear of Python's
# recursion limit. Anything below it is hidden.
_MAX_DEPTH = 100

_CREDENTIAL_NAMES: FrozenSet[str] = frozenset(
    {
        "api_key",
        "access_token",
        "apikey",
        "auth_token",
        "authorization",
        "authorization_token",
        "client_secret",
        "domain_secrets",
        "oci_key",
        "password",
        "private_key",
        "refresh_token",
        "secret",
        "token",
    }
)
_CREDENTIAL_NAME_SUFFIXES: Tuple[str, ...] = (
    "_api_key",
    "_access_token",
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
        "schema_",
        "json_schema",
        "schema_definition",
        "properties",
    }
)
# Kept only inside a JSON schema: "definitions" may also name an ordinary option.
_SCHEMA_DEFINITIONS: FrozenSet[str] = frozenset({"$defs", "definitions"})
_SCHEMA_KEYWORDS: FrozenSet[str] = frozenset(
    {"properties", "items", "anyOf", "oneOf", "allOf", "$ref"}
)


def remove_credentials(arguments: Dict[str, Any]) -> Dict[str, Any]:
    cleaned: Dict[str, Any] = {}
    for name, value in arguments.items():
        try:
            cleaned.update(_clean_dict({name: value}, ancestors={id(arguments)}))
        except Exception:
            # An option that cannot be walked (a container that fails to iterate,
            # or no stack left) is hidden, so the rest is still logged.
            cleaned[name] = HIDDEN_VALUE
    return cleaned


def _is_credential_name(name: str) -> bool:
    lowered = name.lower()
    return lowered in _CREDENTIAL_NAMES or lowered.endswith(_CREDENTIAL_NAME_SUFFIXES)


def _clean_dict(arguments: Dict[Any, Any], ancestors: Set[int]) -> Dict[Any, Any]:
    cleaned: Dict[Any, Any] = {}
    is_schema = not _SCHEMA_KEYWORDS.isdisjoint(arguments)
    for name, value in arguments.items():
        if isinstance(name, str):
            lowered = name.lower()
            if lowered in _SCHEMA_ARGUMENTS or (
                is_schema and lowered in _SCHEMA_DEFINITIONS
            ):
                cleaned[name] = value
                continue
            if _is_credential_name(name):
                continue
            if lowered in _NAME_VALUE_ARGUMENTS:
                if isinstance(value, abc.Mapping):
                    cleaned[name] = {key: HIDDEN_VALUE for key in value}
                    continue
                if _is_list_of_pairs(value):
                    cleaned[name] = [[pair[0], HIDDEN_VALUE] for pair in value]
                    continue
        cleaned[name] = _clean_value(value, ancestors)
    return cleaned


def _is_list_of_pairs(value: Any) -> bool:
    return (
        isinstance(value, (list, tuple))
        and len(value) > 0
        and all(isinstance(pair, (list, tuple)) and len(pair) == 2 for pair in value)
    )


def _clean_value(value: Any, ancestors: Set[int]) -> Any:
    if isinstance(
        value, pydantic.BaseModel
    ) and not jsonable_encoder.has_encoder_extension(value):
        if id(value) in ancestors or len(ancestors) >= _MAX_DEPTH:
            return HIDDEN_VALUE
        ancestors.add(id(value))
        try:
            return _clean_dict(jsonable_encoder.pydantic_model_fields(value), ancestors)
        finally:
            ancestors.discard(id(value))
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
