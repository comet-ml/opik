import concurrent.futures
import gc
import threading
import time
import weakref
from unittest import mock

import pytest

from opik.api_objects import opik_client
from opik.api_objects.agent_config import Config
from opik.api_objects.agent_config.cache import get_global_registry
from opik.api_objects.prompt.prompt_cache import get_global_cache
from opik.decorator.context_manager import start_as_current_trace
from opik.rest_api.types.agent_blueprint_public import AgentBlueprintPublic
from opik.rest_api.types.agent_config_value_public import AgentConfigValuePublic
from opik.rest_api.types import prompt_version_detail

HOST = "http://127.0.0.1:9/api"
OTHER_HOST = "http://127.0.0.2:9/api"


@pytest.fixture(autouse=True)
def clear_caches():
    yield
    get_global_cache().clear()
    get_global_registry().clear()


def _rest_client(template: str, model: str) -> mock.Mock:
    rest = mock.Mock()
    rest.prompts.retrieve_prompt_version.return_value = (
        prompt_version_detail.PromptVersionDetail(
            id="version-id",
            prompt_id="prompt-id",
            template=template,
            type="mustache",
            commit="abc12345",
            template_structure="text",
        )
    )
    rest.projects.retrieve_project.return_value = mock.Mock(id="project-id")
    rest.agent_configs.get_blueprint_by_env.return_value = AgentBlueprintPublic(
        id=f"bp-{model}",
        type="blueprint",
        values=[AgentConfigValuePublic(key="model", type="string", value=model)],
    )
    return rest


def _client(workspace: str, rest: mock.Mock, **kwargs) -> opik_client.Opik:
    kwargs.setdefault("host", HOST)
    client = opik_client.Opik(workspace=workspace, **kwargs)
    client._rest_client = rest
    return client


class AgentConfig(Config):
    model: str = "fallback"


def test_get_prompt__clients_of_different_workspaces__each_gets_its_own_prompt():
    rest_a = _rest_client("template of a", "model-a")
    rest_b = _rest_client("template of b", "model-b")
    client_a = _client("workspace-a", rest_a)
    client_b = _client("workspace-b", rest_b)

    assert client_a.get_prompt("system").prompt == "template of a"
    assert client_b.get_prompt("system").prompt == "template of b"
    rest_b.prompts.retrieve_prompt_version.assert_called_once()


def test_get_prompt__two_servers_with_the_same_workspace__each_gets_its_own_prompt():
    rest_a = _rest_client("template of a", "model-a")
    rest_b = _rest_client("template of b", "model-b")
    client_a = _client("default", rest_a, host=HOST)
    client_b = _client("default", rest_b, host=OTHER_HOST)

    assert client_a.get_prompt("system").prompt == "template of a"
    assert client_b.get_prompt("system").prompt == "template of b"


@pytest.mark.parametrize(
    "client_b_kwargs",
    [{}, {"api_key": "other-key"}, {"host": HOST + "/"}],
    ids=["same_settings", "other_api_key", "host_with_trailing_slash"],
)
def test_get_prompt__two_clients_of_one_workspace__share_the_cache(client_b_kwargs):
    rest_a = _rest_client("template", "model")
    rest_b = _rest_client("template", "model")
    client_a = _client("workspace", rest_a, api_key="key")
    client_b = _client("workspace", rest_b, **{"api_key": "key", **client_b_kwargs})

    client_a.get_prompt("system")
    assert client_b.get_prompt("system").prompt == "template"

    rest_b.prompts.retrieve_prompt_version.assert_not_called()


def test_set_prompt_environments__other_workspace__refetches_its_own_prompt():
    rest_a = _rest_client("template of a", "model-a")
    rest_b = _rest_client("template of b", "model-b")
    client_a = _client("workspace-a", rest_a)
    client_b = _client("workspace-b", rest_b)
    client_a.get_prompt("system")
    client_b.get_prompt("system")

    client_a.set_prompt_environments(prompt_name="system", environments=["prod"])

    assert client_b.get_prompt("system").prompt == "template of b"
    assert rest_b.prompts.retrieve_prompt_version.call_count == 2


def test_get_or_create_config__clients_of_different_workspaces__each_reads_its_own_values(
    monkeypatch,
):
    monkeypatch.setenv("OPIK_URL_OVERRIDE", HOST)
    client_a = _client("workspace-a", _rest_client("t", "model-a"))
    client_b = _client("workspace-b", _rest_client("t", "model-b"))

    with start_as_current_trace(name="request"):
        config_a = client_a.get_or_create_config(fallback=AgentConfig())
        config_b = client_b.get_or_create_config(fallback=AgentConfig())

        assert config_a.model == "model-a"
        assert config_b.model == "model-b"
        assert config_a.model == "model-a"


def test_dropped_client__with_cached_prompt_and_config__is_freed_at_once(
    monkeypatch,
):
    monkeypatch.setenv("OPIK_URL_OVERRIDE", HOST)
    client = _client("default", _rest_client("t", "model"), api_key="key")
    client.get_prompt("system")
    with start_as_current_trace(name="request"):
        client.get_or_create_config(fallback=AgentConfig())
    client_ref = weakref.ref(client)

    gc.disable()
    try:
        del client
        assert client_ref() is None
    finally:
        gc.enable()


def _resolving_rest_client(template: str, model: str, workspace: str) -> mock.Mock:
    rest = _rest_client(template, model)
    rest.check.get_workspace_name.return_value = mock.Mock(workspace_name=workspace)
    return rest


def test_default_workspace__keys_of_different_workspaces__each_gets_its_own_entries(
    monkeypatch,
):
    monkeypatch.setenv("OPIK_URL_OVERRIDE", HOST)
    client_a = _client(
        "default",
        _resolving_rest_client("template of a", "model-a", "workspace-a"),
        api_key="key-a",
    )
    client_b = _client(
        "default",
        _resolving_rest_client("template of b", "model-b", "workspace-b"),
        api_key="key-b",
    )

    assert client_a.get_prompt("system").prompt == "template of a"
    assert client_b.get_prompt("system").prompt == "template of b"
    with start_as_current_trace(name="request"):
        assert client_a.get_or_create_config(fallback=AgentConfig()).model == "model-a"
        assert client_b.get_or_create_config(fallback=AgentConfig()).model == "model-b"


def test_default_workspace__keys_of_one_workspace__share_the_cache():
    rest_b = _resolving_rest_client("template", "model", "workspace")
    client_a = _client(
        "default",
        _resolving_rest_client("template", "model", "workspace"),
        api_key="key-a",
    )
    client_b = _client("default", rest_b, api_key="key-b")

    client_a.get_prompt("system")
    client_b.get_prompt("system")

    rest_b.prompts.retrieve_prompt_version.assert_not_called()


@pytest.mark.parametrize(
    "workspace, api_key",
    [("default", None), ("workspace", "key")],
    ids=["no_api_key", "explicit_workspace"],
)
def test_get_prompt__no_api_key_or_explicit_workspace__no_workspace_lookup(
    workspace, api_key
):
    rest = _rest_client("template", "model")
    client = _client(workspace, rest, api_key=api_key)

    client.get_prompt("system")

    rest.check.get_workspace_name.assert_not_called()


@pytest.mark.parametrize("getter", ["get_prompt", "get_chat_prompt"])
def test_get_prompt__cache_not_used__no_workspace_lookup(getter):
    rest = _rest_client("template", "model")
    rest.prompts.retrieve_prompt_version.side_effect = RuntimeError("fetched")
    client = _client("default", rest, api_key="key")

    with pytest.raises(RuntimeError, match="fetched"):
        getattr(client, getter)("system", no_cache=True)
    with pytest.raises(ValueError):
        getattr(client, getter)("system", version="v1", environment="prod")

    rest.check.get_workspace_name.assert_not_called()


def test_create_config__cache_not_used__no_workspace_lookup():
    rest = _rest_client("template", "model")
    blueprint = rest.agent_configs.get_blueprint_by_env.return_value
    rest.agent_configs.get_latest_blueprint.return_value = blueprint
    rest.agent_configs.get_blueprint_by_id.return_value = blueprint
    client = _client("default", rest, api_key="key")

    client.create_config(AgentConfig())

    rest.agent_configs.update_agent_config.assert_called_once()
    rest.check.get_workspace_name.assert_not_called()


@pytest.mark.parametrize(
    "timeout_in_seconds, lookup_timeout", [(1, 1), (30, 5), (None, 5)]
)
def test_get_or_create_config__workspace_lookup__respects_the_timeout(
    monkeypatch, timeout_in_seconds, lookup_timeout
):
    monkeypatch.setenv("OPIK_URL_OVERRIDE", HOST)
    rest = _resolving_rest_client("template", "model", "workspace")
    client = _client("default", rest, api_key="key")

    with start_as_current_trace(name="request"):
        client.get_or_create_config(
            fallback=AgentConfig(), timeout_in_seconds=timeout_in_seconds
        )

    rest.check.get_workspace_name.assert_called_once_with(
        request_options={"timeout_in_seconds": lookup_timeout, "max_retries": 0}
    )


def test_get_prompt__workspace_lookup_fails__reads_its_own_prompt():
    rest_a = _rest_client("template of a", "model-a")
    rest_a.check.get_workspace_name.side_effect = RuntimeError("unavailable")
    client_a = _client("default", rest_a, api_key="key-a")
    client_b = _client("default", _rest_client("template of b", "model-b"))

    client_b.get_prompt("system")

    assert client_a.get_prompt("system").prompt == "template of a"
    assert client_a.get_prompt("system").prompt == "template of a"
    rest_a.check.get_workspace_name.assert_called_once()


def test_get_prompt__parallel_first_calls__one_workspace_lookup():
    rest = _resolving_rest_client("template", "model", "workspace")
    lookup_started = threading.Event()

    def slow_lookup(**kwargs):
        lookup_started.set()
        time.sleep(0.2)
        return mock.Mock(workspace_name="workspace")

    rest.check.get_workspace_name.side_effect = slow_lookup
    client = _client("default", rest, api_key="key")

    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(lambda _: client.get_prompt("system"), range(8)))

    assert lookup_started.is_set()
    assert {result.prompt for result in results} == {"template"}
    rest.check.get_workspace_name.assert_called_once_with(
        request_options={"timeout_in_seconds": 5, "max_retries": 0}
    )
