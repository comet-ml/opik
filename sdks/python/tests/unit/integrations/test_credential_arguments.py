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
