import pytest

import opik.config


def test_unit_tests_ignore_the_developer_opik_config(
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
