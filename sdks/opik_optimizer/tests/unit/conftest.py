# mypy: disable-error-code=no-untyped-def

"""
Unit test fixtures are provided via plugin modules under `tests/unit/fixtures/`.

They are registered from the package-level `sdks/opik_optimizer/conftest.py`
to satisfy modern pytest restrictions around `pytest_plugins`.
"""

import pytest
from opik import config as opik_config
from opik.api_objects import connection_resources, opik_client

# Nothing listens on port 9 here, so a request that gets past the mocks is
# refused instead of reaching an Opik server. The REST client retries a refused
# connection with backoff, so a unit test that reaches it is slow: stub the
# client in that test.
_UNREACHABLE_OPIK_URL = "http://127.0.0.1:9/api"

# CI sets these to turn telemetry off, so they stay as the environment has them.
_KEPT_OPIK_VARIABLES = frozenset(
    {
        "OPIK_SENTRY_ENABLE",
        "OPIK_ANALYTICS_ENABLE",
        "OPIK_ENABLE_LITELLM_MODELS_MONITORING",
    }
)


@pytest.fixture(autouse=True)
def isolate_from_real_opik_workspace(
    tmp_path_factory: pytest.TempPathFactory, monkeypatch: pytest.MonkeyPatch
):
    """Keep unit tests away from the developer's Opik configuration.

    Without this, `~/.opik.config` or the `OPIK_*` variables point the Opik
    client at the developer's own workspace, and unit tests create
    optimizations and upload traces there. Integration and e2e tests are not
    affected: this conftest only applies under `tests/unit`.
    """
    empty_config = tmp_path_factory.mktemp("opik") / "opik.config"
    empty_config.write_text("[opik]\n")
    monkeypatch.setenv("OPIK_CONFIG_PATH", str(empty_config))
    for field_name in opik_config.OpikConfig.model_fields:
        variable = f"OPIK_{field_name.upper()}"
        if variable not in _KEPT_OPIK_VARIABLES:
            monkeypatch.delenv(variable, raising=False)
    monkeypatch.setenv("OPIK_URL_OVERRIDE", _UNREACHABLE_OPIK_URL)
    # Give the test its own connection cache. Connections that e2e or
    # integration tests in this process still hold stay open with their queued
    # data, and the ones made here are dropped unsent when the test ends.
    unit_test_connections = connection_resources.ConnectionResourceManager()
    monkeypatch.setattr(connection_resources, "MANAGER", unit_test_connections)
    opik_client.reset_global_client(end_client=False)
    yield
    opik_client.reset_global_client(end_client=False)
    unit_test_connections.close_all(flush=False)
