import pytest

import opik
import opik.config
from opik.api_objects import connection_resources

# Captured at import, before the autouse fixture swaps in a per-test cache: this
# is the cache that e2e and integration tests in the same process share.
_PROCESS_CONNECTIONS = connection_resources.MANAGER


def test_opik_config__developer_config_in_home__not_read(
    tmp_path, monkeypatch: pytest.MonkeyPatch
) -> None:
    home = tmp_path / "home"
    home.mkdir()
    (home / ".opik.config").write_text(
        "[opik]\n"
        "api_key = developer-key\n"
        "workspace = developer-workspace\n"
        "url_override = https://opik.example.com/api\n"
    )
    monkeypatch.setenv("HOME", str(home))

    config = opik.config.OpikConfig()

    assert config.api_key is None
    assert config.workspace != "developer-workspace"
    assert "opik.example.com" not in config.url_override


def test_opik_client__made_in_unit_test__process_connections_untouched() -> None:
    connections_before = _PROCESS_CONNECTIONS.active_connection_count()

    opik.Opik(project_name="unit-test")

    assert connection_resources.MANAGER is not _PROCESS_CONNECTIONS
    assert connection_resources.MANAGER.active_connection_count() == 1
    assert _PROCESS_CONNECTIONS.active_connection_count() == connections_before
