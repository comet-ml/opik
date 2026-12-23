import types
from typing import Dict, Optional

import pydantic

from opik.integrations import _credential_arguments


def test_remove_credentials__mcp_server_env__names_kept_values_hidden():
    tools = [
        {
            "type": "mcp",
            "name": "files",
            "command": "npx",
            "args": ["-y", "files-server"],
            "env": {"FILES_TOKEN": "fake-env-value"},
        }
    ]

    cleaned = _credential_arguments.remove_credentials({"tools": tools})

    assert cleaned == {
        "tools": [
            {
                "type": "mcp",
                "name": "files",
                "command": "npx",
                "args": ["-y", "files-server"],
                "env": {"FILES_TOKEN": "***"},
            }
        ]
    }
    assert tools[0]["env"] == {"FILES_TOKEN": "fake-env-value"}


def test_remove_credentials__structured_output_schema__logged_as_given():
    response_format = {
        "type": "json_schema",
        "json_schema": {
            "name": "account",
            "schema": {
                "type": "object",
                "properties": {
                    "api_key": {"type": "string"},
                    "password": {"type": "string"},
                    "headers": {"type": "object"},
                },
            },
        },
    }

    cleaned = _credential_arguments.remove_credentials(
        {"response_format": response_format}
    )

    assert cleaned == {"response_format": response_format}


def _nest(levels, innermost):
    value = innermost
    for _ in range(levels):
        value = {"options": [value]}
    return value


def test_remove_credentials__deeply_nested_options__cleaned_at_every_level():
    arguments = {"extra_body": _nest(20, {"api_key": "fake-key", "top_k": 3})}

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == {"extra_body": _nest(20, {"top_k": 3})}
    assert arguments == {"extra_body": _nest(20, {"api_key": "fake-key", "top_k": 3})}


def test_remove_credentials__deeply_nested_tool_schema__logged_as_given():
    parameters = {"type": "object", "properties": _nest(20, {"password": {}})}
    arguments = {"tools": _nest(20, {"type": "function", "parameters": parameters})}

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == arguments


def test_remove_credentials__circular_arguments__repeated_container_hidden():
    arguments = {"model": "gpt-4o-mini", "api_key": "fake-key"}
    arguments["extra_body"] = {"parent": arguments}

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == {"model": "gpt-4o-mini", "extra_body": {"parent": "***"}}
    assert arguments["api_key"] == "fake-key"
    assert arguments["extra_body"]["parent"] is arguments


def test_remove_credentials__nested_past_depth_limit__rest_hidden():
    arguments = {"extra_body": _nest(5_000, {"api_key": "fake-key"})}

    cleaned = _credential_arguments.remove_credentials(arguments)

    # 100 containers are kept: the call's arguments, 49 dict and list pairs, a dict.
    assert cleaned == {"extra_body": _nest(49, {"options": "***"})}


class _McpTool(pydantic.BaseModel):
    type: str
    server_url: str
    headers: Dict[str, str]
    authorization: Optional[str] = None


def test_remove_credentials__tool_given_as_model_object__cleaned_like_a_dict():
    tool = _McpTool(
        type="mcp",
        server_url="https://mcp.example.com",
        headers={"X-Key": "fake-header-value"},
        authorization="fake-token",
    )

    cleaned = _credential_arguments.remove_credentials({"tools": [tool]})

    assert cleaned == {
        "tools": [
            {
                "type": "mcp",
                "server_url": "https://mcp.example.com",
                "headers": {"X-Key": "***"},
            }
        ]
    }
    assert tool.authorization == "fake-token"


def test_remove_credentials__headers_as_mapping_or_pairs__names_kept_values_hidden():
    arguments = {
        "extra_headers": types.MappingProxyType({"X-Key": "fake-header-value"}),
        "headers": [("X-Other", "fake-header-value")],
        "env": "production",
    }

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == {
        "extra_headers": {"X-Key": "***"},
        "headers": [["X-Other", "***"]],
        "env": "production",
    }


class _UnreadableOptions(dict):
    def items(self):
        raise RuntimeError("cannot be read")


class _TooDeepOptions(dict):
    def items(self):
        raise RecursionError("maximum recursion depth exceeded")


def test_remove_credentials__option_that_cannot_be_read__only_that_option_hidden():
    arguments = {
        "model": "gpt-4o-mini",
        "extra_body": _UnreadableOptions(api_key="fake-key"),
        "metadata": {"options": _TooDeepOptions(api_key="fake-key")},
    }

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == {"model": "gpt-4o-mini", "extra_body": "***", "metadata": "***"}


def test_remove_credentials__schema_definitions__logged_as_given():
    schema = {
        "type": "object",
        "properties": {"secret": {"$ref": "#/$defs/Secret"}},
        "$defs": {
            "Secret": {"type": "object", "properties": {"value": {"type": "string"}}},
            "Env": {"type": "object", "properties": {"region": {"type": "string"}}},
        },
        "definitions": {"Password": {"type": "string"}},
    }

    cleaned = _credential_arguments.remove_credentials(
        {"extra_body": {"guided_json": schema}}
    )

    assert cleaned == {"extra_body": {"guided_json": schema}}


def test_remove_credentials__definitions_outside_a_schema__cleaned():
    arguments = {
        "extra_body": {
            "definitions": {"gateway": {"region": "eu", "api_key": "fake-key"}},
            "$defs": {"gateway": {"region": "eu", "token": "fake-token"}},
        }
    }

    cleaned = _credential_arguments.remove_credentials(arguments)

    assert cleaned == {
        "extra_body": {
            "definitions": {"gateway": {"region": "eu"}},
            "$defs": {"gateway": {"region": "eu"}},
        }
    }


def test_remove_credentials__dumped_response_text_format__schema_logged_as_given():
    # A dumped Responses API object names the schema field `schema_`.
    text = {
        "format": {
            "type": "json_schema",
            "schema_": {
                "type": "object",
                "properties": {"secret": {"type": "string"}},
                "dependentRequired": {"secret": ["region"]},
            },
        }
    }

    cleaned = _credential_arguments.remove_credentials({"text": text})

    assert cleaned == {"text": text}
