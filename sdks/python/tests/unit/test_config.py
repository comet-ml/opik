import configparser
import io
from pathlib import Path
from unittest.mock import mock_open, patch

import pytest
import pydantic

from opik.config import CONFIG_FILE_PATH_DEFAULT, OpikConfig


@pytest.fixture(autouse=True)
def mock_env_and_file(monkeypatch):
    monkeypatch.delenv("OPIK_API_KEY", raising=False)
    monkeypatch.delenv("OPIK_WORKSPACE", raising=False)
    monkeypatch.delenv("OPIK_URL_OVERRIDE", raising=False)

    with patch("builtins.open", side_effect=FileNotFoundError):
        yield


@patch("builtins.open", new_callable=mock_open)
@patch("pathlib.Path.expanduser", return_value=Path("/fake/path/config.ini"))
def test_save_to_file_content(mock_expanduser, mock_open_file):
    config = OpikConfig(
        api_key="test_api_key",
        url_override="http://test-url",
        workspace="test_workspace",
    )

    config.save_to_file()

    # Assert the file was opened with the correct path and mode
    mock_open_file.assert_called_once()
    assert Path(mock_open_file.call_args_list[0].args[0]) == Path(
        "/fake/path/config.ini"
    )
    assert mock_open_file.call_args_list[0].kwargs == {
        "encoding": "utf-8",
        "mode": "w+",
    }

    # Get the file handle to check what was written
    handle = mock_open_file()

    # Collect all the written content
    written_content = "".join(call.args[0] for call in handle.write.call_args_list)

    # Create a config parser to parse the written content
    parsed_config = configparser.ConfigParser()
    parsed_config.read_string(written_content)

    # Assert the correct content was written to the file
    assert parsed_config["opik"]["url_override"] == "http://test-url"
    assert parsed_config["opik"]["workspace"] == "test_workspace"
    assert parsed_config["opik"]["api_key"] == "test_api_key"


@patch("builtins.open", new_callable=mock_open)
@patch("pathlib.Path.expanduser", return_value=Path("/fake/path/config.ini"))
def test_save_to_file_without_api_key(mock_expanduser, mock_open_file):
    config = OpikConfig(url_override="http://test-url", workspace="test_workspace")

    config.save_to_file()

    # Get the file handle to check what was written
    handle = mock_open_file()

    # Collect all the written content
    written_content = "".join(call.args[0] for call in handle.write.call_args_list)

    # Create a config parser to parse the written content
    parsed_config = configparser.ConfigParser()
    parsed_config.read_string(written_content)

    # Assert the correct content was written to the file, without the API key
    assert parsed_config["opik"]["url_override"] == "http://test-url"
    assert parsed_config["opik"]["workspace"] == "test_workspace"
    assert "api_key" not in parsed_config["opik"]


def test_default_llm__not_set__is_gpt_6_luna(monkeypatch):
    monkeypatch.delenv("OPIK_DEFAULT_LLM", raising=False)
    assert OpikConfig().default_llm == "openai/gpt-6-luna"


def test_default_llm_loaded_from_env(monkeypatch):
    monkeypatch.setenv("OPIK_DEFAULT_LLM", "gpt-4.1-mini")

    config = OpikConfig()

    assert config.default_llm == "gpt-4.1-mini"


def test_environment_loaded_from_env(monkeypatch):
    monkeypatch.setenv("OPIK_ENVIRONMENT", "production")

    config = OpikConfig()

    assert config.environment == "production"


def test_environment_defaults_to_none():
    config = OpikConfig()

    assert config.environment is None


def test_runner_poll_interval_defaults_to_half_second():
    config = OpikConfig()

    assert config.runner_poll_interval == 0.5


def test_runner_poll_interval_loaded_from_env(monkeypatch):
    monkeypatch.setenv("OPIK_RUNNER_POLL_INTERVAL", "2.5")

    config = OpikConfig()

    assert config.runner_poll_interval == 2.5


@patch("builtins.open", new_callable=mock_open)
@patch("pathlib.Path.expanduser", return_value=Path("/fake/path/config.ini"))
def test_save_to_file_does_not_persist_environment(mock_expanduser, mock_open_file):
    config = OpikConfig(
        url_override="http://test-url",
        workspace="test_workspace",
        environment="production",
    )

    config.save_to_file()

    handle = mock_open_file()
    written_content = "".join(call.args[0] for call in handle.write.call_args_list)

    parsed_config = configparser.ConfigParser()
    parsed_config.read_string(written_content)

    assert "environment" not in parsed_config["opik"]


@pytest.mark.parametrize("blank_path", ["", "   ", "\t"])
def test_blank_opik_config_path_falls_back_to_default(monkeypatch, blank_path):
    """
    ``os.getenv(..., default)`` only applies when the variable is missing.
    A blank assignment (Windows ``set OPIK_CONFIG_PATH=``, a `.env` line
    with no value) would otherwise resolve to the current directory and
    ignore ``~/.opik.config``.
    """
    monkeypatch.setenv("OPIK_CONFIG_PATH", blank_path)

    config = OpikConfig()

    assert config.config_file_fullpath == Path(CONFIG_FILE_PATH_DEFAULT).expanduser()


def test_unset_opik_config_path_uses_default(monkeypatch):
    monkeypatch.delenv("OPIK_CONFIG_PATH", raising=False)

    config = OpikConfig()

    assert config.config_file_fullpath == Path(CONFIG_FILE_PATH_DEFAULT).expanduser()


@pytest.mark.parametrize("blank_key", ["", "   ", "\t"])
def test_blank_opik_api_key_from_env_is_treated_as_missing(monkeypatch, blank_key):
    """
    A blank assignment (Windows ``set OPIK_API_KEY=``, a `.env` line with
    no value) must behave like no key at all; otherwise the key looks
    configured while an empty Authorization header is sent.
    """
    monkeypatch.setenv("OPIK_API_KEY", blank_key)

    config = OpikConfig()

    assert config.api_key is None


@pytest.mark.parametrize("blank_key", ["", "   ", "\t"])
def test_blank_opik_api_key_passed_directly_is_treated_as_missing(blank_key):
    config = OpikConfig(api_key=blank_key)

    assert config.api_key is None


def test_opik_api_key_with_surrounding_whitespace_is_stripped():
    config = OpikConfig(api_key="  test_api_key  ")

    assert config.api_key == "test_api_key"


@pytest.mark.parametrize("non_string_key", [123, True, ["key"]])
def test_non_string_opik_api_key_raises_validation_error(non_string_key):
    with pytest.raises(pydantic.ValidationError):
        OpikConfig(api_key=non_string_key)


@pytest.mark.parametrize("blank_key", ["", "   ", "\t"])
def test_blank_opik_api_key_is_misconfigured_for_cloud(monkeypatch, blank_key):
    monkeypatch.delenv("OPIK_TRACK_DISABLE", raising=False)
    monkeypatch.setenv("OPIK_API_KEY", blank_key)

    config = OpikConfig()

    is_misconfigured, diagnostic = config.get_misconfiguration_detection_results()
    assert is_misconfigured is True
    assert diagnostic is not None
    assert "API key must be specified" in diagnostic


def test_present_opik_api_key_is_not_misconfigured_for_cloud(monkeypatch):
    # OPIK_TRACK_DISABLE may be inherited from the shell; remove it so the
    # result depends only on the key being present.
    monkeypatch.delenv("OPIK_TRACK_DISABLE", raising=False)
    monkeypatch.setenv("OPIK_API_KEY", "test_api_key")

    config = OpikConfig()

    assert config.api_key == "test_api_key"
    is_misconfigured, _ = config.get_misconfiguration_detection_results()
    assert is_misconfigured is False


def test_custom_opik_config_path_is_honored(monkeypatch, tmp_path):
    custom = tmp_path / "custom.opik.config"
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(custom))

    config = OpikConfig()

    assert config.config_file_fullpath == custom


def test_padded_opik_config_path_is_honored(monkeypatch, tmp_path):
    custom = tmp_path / "custom.opik.config"
    monkeypatch.setenv("OPIK_CONFIG_PATH", f"  {custom}  ")

    config = OpikConfig()

    assert config.config_file_fullpath == custom


@patch("builtins.open", new_callable=mock_open)
@patch("pathlib.Path.expanduser", return_value=Path("/fake/path/config.ini"))
def test_save_to_file_value_with_percent_sign(mock_expanduser, mock_open_file):
    # configparser interpolation treated "%" as syntax, so saving raised ValueError.
    OpikConfig(project_name="100% coverage").save_to_file()

    handle = mock_open_file()
    written_content = "".join(call.args[0] for call in handle.write.call_args_list)
    parsed_config = configparser.ConfigParser(interpolation=None)
    parsed_config.read_string(written_content)

    assert parsed_config["opik"]["project_name"] == "100% coverage"


def test_read_config_file_value_with_percent_sign(tmp_path, monkeypatch):
    # Reading such a value raised InterpolationSyntaxError, so every OpikConfig()
    # failed while the file contained it.
    config_path = tmp_path / "opik.config"
    config_path.write_text("[opik]\nproject_name = 100% coverage\n", encoding="utf-8")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_path))
    monkeypatch.delenv("OPIK_PROJECT_NAME", raising=False)

    with patch("builtins.open", wraps=io.open):
        assert OpikConfig().project_name == "100% coverage"


@pytest.mark.parametrize(
    "attr_string, expected_url_override",
    [
        # {"baseUrl": "https://opik.example.com/"}
        (
            "eyJiYXNlVXJsIjogImh0dHBzOi8vb3Bpay5leGFtcGxlLmNvbS8ifQ==",
            "https://opik.example.com/opik/api/",
        ),
        ("!!!not-base64!!!", "https://www.comet.com/opik/api/"),
        ("aGVsbG8=", "https://www.comet.com/opik/api/"),
        ("WyJ4Il0=", "https://www.comet.com/opik/api/"),
    ],
)
def test_opik_config__url_override_from_api_key_attributes__expected_url_override(
    monkeypatch, tmp_path, attr_string, expected_url_override
):
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(tmp_path / "missing.config"))
    monkeypatch.delenv("OPIK_URL_OVERRIDE", raising=False)

    config = OpikConfig(api_key="abc123*" + attr_string)

    assert config.url_override == expected_url_override


def test_read_config_file__utf8_bom__values_are_read(tmp_path, monkeypatch):
    # opik.ps1 creates the file with `Out-File -Encoding UTF8`, which adds a BOM in
    # Windows PowerShell 5.1. The BOM made every OpikConfig() raise
    # MissingSectionHeaderError.
    config_path = tmp_path / "opik.config"
    config_path.write_bytes(
        b"\xef\xbb\xbf[opik]\r\n"
        b"url_override = http://localhost:5173/api/\r\n"
        b"workspace = my-workspace\r\n"
    )
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_path))

    with patch("builtins.open", wraps=io.open):
        config = OpikConfig()

    assert config.url_override == "http://localhost:5173/api/"
    assert config.workspace == "my-workspace"


def test_save_to_file__non_ascii_value__read_back_unchanged(tmp_path, monkeypatch):
    # save_to_file() writes UTF-8, but the file was read with the locale encoding,
    # so "café" came back as "cafÃ©" where that encoding isn't UTF-8 (Windows).
    config_path = tmp_path / "opik.config"
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_path))
    monkeypatch.delenv("OPIK_PROJECT_NAME", raising=False)

    with patch("builtins.open", wraps=io.open):
        OpikConfig(project_name="café").save_to_file()
        assert OpikConfig().project_name == "café"


def test_read_config_file__legacy_ansi_encoding__values_are_read(tmp_path, monkeypatch):
    # A file hand-edited in an ANSI editor is not valid UTF-8. It loaded before the
    # switch to "utf-8-sig", so it must not start crashing OpikConfig().
    config_path = tmp_path / "opik.config"
    config_path.write_bytes(b"[opik]\r\nproject_name = caf\xe9\r\n")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_path))
    monkeypatch.delenv("OPIK_PROJECT_NAME", raising=False)

    with (
        patch("builtins.open", wraps=io.open),
        patch("locale.getpreferredencoding", return_value="cp1252"),
    ):
        config = OpikConfig()

    assert config.project_name == "café"


@pytest.mark.parametrize(
    "env_var, field, default",
    [
        ("OPIK_TRACK_DISABLE", "track_disable", False),
        ("OPIK_BACKGROUND_WORKERS", "background_workers", 4),
        ("OPIK_CONSOLE_LOGGING_LEVEL", "console_logging_level", "INFO"),
        ("OPIK_FILE_LOGGING_LEVEL", "file_logging_level", None),
        ("OPIK_DEFAULT_FLUSH_TIMEOUT", "default_flush_timeout", None),
        (
            "OPIK_CONNECTION_MONITOR_PING_INTERVAL",
            "connection_monitor_ping_interval",
            10,
        ),
        ("OPIK_PROMPT_CACHE_TTL_SECONDS", "prompt_cache_ttl_seconds", 300),
    ],
)
@pytest.mark.parametrize("blank", ["", " "], ids=["empty", "space"])
def test_opik_config__empty_env_var_for_non_text_setting__default_is_used(
    monkeypatch, env_var, field, default, blank
):
    # An empty value (`OPIK_TRACK_DISABLE=` in a .env file, or a compose
    # `${VAR}` that is not set) failed validation on `import opik`.
    monkeypatch.setenv(env_var, blank)

    assert getattr(OpikConfig(), field) == default


def test_opik_config__empty_env_var_for_non_text_setting__config_file_value_is_used(
    tmp_path, monkeypatch
):
    config_path = tmp_path / "opik.config"
    config_path.write_text("[opik]\ntrack_disable = true\n", encoding="utf-8")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(config_path))
    monkeypatch.setenv("OPIK_TRACK_DISABLE", "")

    with patch("builtins.open", wraps=io.open):
        assert OpikConfig().track_disable is True


@pytest.mark.parametrize(
    "env_var, field",
    [
        ("OPIK_ANALYTICS_URL", "analytics_url"),
        ("OPIK_SENTRY_DSN", "sentry_dsn"),
        ("OPIK_URL_OVERRIDE", "url_override"),
        ("OPIK_PROJECT_NAME", "project_name"),
    ],
)
def test_opik_config__empty_env_var_for_text_setting__empty_value_is_kept(
    monkeypatch, env_var, field
):
    # An empty OPIK_ANALYTICS_URL or OPIK_SENTRY_DSN is how reporting is turned off.
    monkeypatch.setenv(env_var, "")

    assert getattr(OpikConfig(), field) == ""


@pytest.mark.parametrize("env_var", ["OPIK_ANALYTICS_ENABLE", "OPIK_SENTRY_ENABLE"])
@pytest.mark.parametrize("blank", ["", " "], ids=["empty", "space"])
def test_opik_config__empty_env_var_for_telemetry_switch__still_rejected(
    monkeypatch, env_var, blank
):
    monkeypatch.setenv(env_var, blank)

    with pytest.raises(pydantic.ValidationError):
        OpikConfig()
