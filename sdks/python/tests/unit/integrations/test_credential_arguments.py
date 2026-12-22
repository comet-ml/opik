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
