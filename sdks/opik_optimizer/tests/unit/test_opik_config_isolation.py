import pathlib

import pytest

import opik
import opik.config
from opik.api_objects import connection_resources

# Captured at import, before the autouse fixture swaps in a per-test cache: this
# is the cache that e2e and integration tests in the same process share.
_PROCESS_CONNECTIONS = connection_resources.MANAGER


_UNIT_CONFTEST = pathlib.Path(__file__).with_name("conftest.py")
# The URL the unit conftest points the client at.
_UNREACHABLE_OPIK_URL = "http://127.0.0.1:9/api"

_DEVELOPER_CONFIG_FILE = (
    "[opik]\n"
    "api_key = developer-key\n"
    "workspace = developer-workspace\n"
    "url_override = https://opik.example.com/api\n"
    "track_disable = true\n"
)

_DEVELOPER_VARIABLES = {
    "OPIK_API_KEY": "developer-key",
    "OPIK_WORKSPACE": "developer-workspace",
    "OPIK_URL_OVERRIDE": "https://opik.example.com/api",
    "OPIK_TRACK_DISABLE": "true",
}

_TEST_READING_THE_CONFIG = f"""
import opik.config


def test_config():
    config = opik.config.OpikConfig()

    assert config.api_key is None
    assert config.workspace == "default"
    assert config.url_override == {_UNREACHABLE_OPIK_URL!r}
    assert config.track_disable is False
"""


@pytest.mark.parametrize("source", ["config_file", "environment_variables"])
def test_opik_config__developer_settings_in_place__unit_tests_get_isolated_values(
    source: str, pytester: pytest.Pytester, monkeypatch: pytest.MonkeyPatch
) -> None:
    if source == "config_file":
        home = pytester.mkdir("home")
        (home / ".opik.config").write_text(_DEVELOPER_CONFIG_FILE)
        monkeypatch.setenv("HOME", str(home))
        monkeypatch.delenv("OPIK_CONFIG_PATH")
    else:
        for name, value in _DEVELOPER_VARIABLES.items():
            monkeypatch.setenv(name, value)
    pytester.makeconftest(_UNIT_CONFTEST.read_text())
    pytester.makepyfile(_TEST_READING_THE_CONFIG)

    result = pytester.runpytest("-p", "no:cacheprovider", "-p", "no:asyncio")

    result.assert_outcomes(passed=1)


def test_opik_client__made_in_unit_test__process_connections_untouched() -> None:
    connections_before = _PROCESS_CONNECTIONS.active_connection_count()

    opik.Opik(project_name="unit-test")

    assert connection_resources.MANAGER is not _PROCESS_CONNECTIONS
    assert connection_resources.MANAGER.active_connection_count() == 1
    assert _PROCESS_CONNECTIONS.active_connection_count() == connections_before
