# mypy: disable-error-code=no-untyped-def

"""
Unit test fixtures are provided via plugin modules under `tests/unit/fixtures/`.

They are registered from the package-level `sdks/opik_optimizer/conftest.py`
to satisfy modern pytest restrictions around `pytest_plugins`.
"""

import pytest
from opik.api_objects import opik_client

# Nothing listens on port 9 here, so a request that gets past the mocks fails at
# once on this machine instead of reaching an Opik server.
_UNREACHABLE_OPIK_URL = "http://127.0.0.1:9/api"


@pytest.fixture(autouse=True)
def isolate_from_real_opik_workspace(tmp_path, monkeypatch: pytest.MonkeyPatch):
    """Keep unit tests away from the developer's Opik configuration.

    Without this, `~/.opik.config` or the `OPIK_*` variables point the Opik
    client at the developer's own workspace, and unit tests create
    optimizations and upload traces there. Integration and e2e tests are not
    affected: this conftest only applies under `tests/unit`.
    """
    empty_config = tmp_path / "opik.config"
    empty_config.write_text("[opik]\n")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(empty_config))
    monkeypatch.delenv("OPIK_API_KEY", raising=False)
    monkeypatch.delenv("OPIK_WORKSPACE", raising=False)
    monkeypatch.setenv("OPIK_URL_OVERRIDE", _UNREACHABLE_OPIK_URL)
    opik_client.reset_global_client(end_client=False)
    yield
    opik_client.reset_global_client(end_client=False)
