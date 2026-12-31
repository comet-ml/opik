import asyncio
import importlib.metadata
import json
import logging
import sys
import types
from contextlib import asynccontextmanager, contextmanager
from types import SimpleNamespace

import pytest

from opik.evaluation.metrics.llm_judges import g_eval
from opik.evaluation.models import models_factory
from opik.evaluation.models.litellm import litellm_chat_model, response_parser
from opik.evaluation.models import base_model
from opik.evaluation.metrics import score_result

from ....testlib import patch_submodule


def _install_litellm_stub(monkeypatch, *, supported_params=None):
    stub_module = types.ModuleType("litellm")
    stub_module.suppress_debug_info = False
    stub_module._calls = []

    if supported_params is None:
        supported_params = ["temperature", "response_format"]

    def completion(model, messages, **kwargs):
        stub_module._calls.append((model, messages, kwargs))
        return SimpleNamespace(
            choices=[SimpleNamespace(message=SimpleNamespace(content="ok"))]
        )

    async def acompletion(model, messages, **kwargs):
        # Async version for testing
        return await completion(model, messages, **kwargs)

    def get_supported_openai_params(model):
        return list(supported_params)

    def get_llm_provider(model):
        return ("openai", "openai")

    stub_module.completion = completion
    stub_module.acompletion = acompletion
    stub_module.get_supported_openai_params = get_supported_openai_params
    stub_module.get_llm_provider = get_llm_provider
    stub_module.utils = SimpleNamespace(UnsupportedParamsError=Exception)
    stub_module.exceptions = SimpleNamespace(BadRequestError=Exception)
    stub_module.callbacks = []

    monkeypatch.setitem(sys.modules, "litellm", stub_module)

    # Mock the track_completion decorator to be a no-op for unit tests
    def mock_track_completion(project_name=None):
        def decorator(func):
            # Mark as tracked to prevent actual tracking
            func.opik_tracked = True
            return func

        return decorator

    litellm_integration_stub = types.ModuleType("opik.integrations.litellm")
    litellm_integration_stub.track_completion = mock_track_completion
    # `LiteLLMChatModel.__init__` reaches this with `import opik.integrations.litellm
    # as litellm_integration`, which binds through the parent package's attribute
    # rather than through `sys.modules`. Patching `sys.modules` alone leaves the
    # stub in place only until some other test imports the real submodule.
    patch_submodule(monkeypatch, "opik.integrations.litellm", litellm_integration_stub)

    return stub_module


@pytest.fixture(autouse=True)
def _clear_model_cache():
    models_factory._MODEL_CACHE.clear()
    yield
    models_factory._MODEL_CACHE.clear()


def test_litellm_chat_model__litellm_not_installed__error_names_the_extra(
    monkeypatch,
):
    monkeypatch.setitem(sys.modules, "litellm", None)

    with pytest.raises(ImportError, match=r'pip install "opik\[evaluation\]"'):
        litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o")


def test_litellm_chat_model__litellm_too_old__error_asks_to_upgrade(monkeypatch):
    monkeypatch.setitem(sys.modules, "litellm", types.ModuleType("litellm"))
    monkeypatch.setattr(importlib.metadata, "version", lambda name: "1.70.0")

    with pytest.raises(ImportError, match=r"requires litellm>=.*1\.70\.0 is installed"):
        litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o")


def test_models_factory_reuses_cached_instance(monkeypatch):
    _install_litellm_stub(monkeypatch)

    first_gpt5 = models_factory.get("gpt-5-nano")
    second_gpt5 = models_factory.get("gpt-5-nano")

    first_gpt4 = models_factory.get("gpt-4o")
    second_gpt4 = models_factory.get("gpt-4o")

    assert first_gpt5 is second_gpt5
    assert first_gpt4 is second_gpt4
    assert first_gpt5 is not first_gpt4


def test_models_factory_cache_freezes_unhashable(monkeypatch):
    _install_litellm_stub(monkeypatch)

    params = {"metadata": {"labels": ["a", "b"], "nested": {"c"}}}
    first = models_factory.get("gpt-4o", **params)
    second = models_factory.get("gpt-4o", **params)

    assert first is second


def test_models_factory_default_model(monkeypatch):
    _install_litellm_stub(monkeypatch)

    default_instance = models_factory.get(None)

    assert default_instance.model_name == "openai/gpt-6-luna"


def test_models_factory_default_model_from_env(monkeypatch):
    _install_litellm_stub(monkeypatch)
    monkeypatch.setenv("OPIK_DEFAULT_LLM", "gpt-4o-mini")

    default_instance = models_factory.get(None)

    assert default_instance.model_name == "gpt-4o-mini"


class TestCoerceTemperatureToFloat:
    """The helper underpins every "is temperature 1?" check on the
    LiteLLM path (GPT-5 filter, Anthropic reasoning_effort conflict).
    Pin its semantics directly so the indirect tests above don't
    over-couple to incidental call-site behavior.
    """

    def test_returns_float_for_int(self):
        from opik.evaluation.models.litellm import util

        assert util.coerce_temperature_to_float(1) == 1.0

    def test_returns_float_for_float(self):
        from opik.evaluation.models.litellm import util

        assert util.coerce_temperature_to_float(0.5) == 0.5

    def test_returns_float_for_numeric_string(self):
        from opik.evaluation.models.litellm import util

        # The bug the reviewer flagged: `temperature="1"` would compare
        # unequal to `1` and trigger an unwanted drop. Pinning the
        # coercion path directly here so regressions surface fast.
        assert util.coerce_temperature_to_float("1") == 1.0
        assert util.coerce_temperature_to_float("1.0") == 1.0
        assert util.coerce_temperature_to_float(" 0.7 ") == 0.7

    def test_returns_none_for_non_numeric_string(self):
        from opik.evaluation.models.litellm import util

        assert util.coerce_temperature_to_float("not-a-number") is None

    def test_returns_none_for_none(self):
        from opik.evaluation.models.litellm import util

        assert util.coerce_temperature_to_float(None) is None

    def test_returns_none_for_arbitrary_object(self):
        from opik.evaluation.models.litellm import util

        assert util.coerce_temperature_to_float(object()) is None


def test_litellm_chat_model_drops_temperature_for_gpt5(monkeypatch, caplog):
    stub = _install_litellm_stub(monkeypatch)

    caplog.set_level(logging.WARNING)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-5-nano",
        temperature=0.5,
    )

    assert any(
        "temperature" in record.message and "Dropping" in record.message
        for record in caplog.records
    )

    caplog.clear()
    model.generate_string("hello")

    # Assert against the actual outbound call, not on the private
    # `_completion_kwargs` constructor state — the contract callers
    # care about is "what gets sent to litellm.completion".
    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs
    assert not caplog.records


def test_litellm_chat_model_drops_temperature_for_provider_prefixed_gpt5(
    monkeypatch, caplog
):
    stub = _install_litellm_stub(monkeypatch)

    caplog.set_level(logging.WARNING)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="openai/gpt-5-nano",
        temperature=1e-8,
    )

    assert any(
        "temperature" in record.message and "Dropping" in record.message
        for record in caplog.records
    )

    caplog.clear()
    model.generate_string("hello")

    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs
    assert not caplog.records


@pytest.mark.parametrize(
    "model_name",
    [
        "gpt-6-luna",
        "openai/gpt-6.1-sol",
        "openrouter/openai/gpt-6-luna",
        "azure/gpt-5-mini",
    ],
)
def test_litellm_chat_model__gpt6__drops_temperature_and_logprobs(
    monkeypatch, model_name
):
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)
    model.generate_string("hello", temperature=0.0, logprobs=True, top_logprobs=20)

    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs
    assert "logprobs" not in kwargs
    assert "top_logprobs" not in kwargs


@pytest.mark.parametrize(
    "model_name", ["openrouter/openai/gpt-4o", "openrouter/openai/gpt-oss-120b"]
)
def test_litellm_chat_model__routed_model_outside_gpt5_family__temperature_and_logprobs_kept(
    monkeypatch, model_name
):
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)
    model.generate_string("hello", temperature=0.0, logprobs=True, top_logprobs=20)

    _, _, kwargs = stub._calls[-1]
    assert kwargs["temperature"] == 0.0
    assert kwargs["logprobs"] is True
    assert kwargs["top_logprobs"] == 20


def test_litellm_chat_model__model_map_refuses_sampling__warning_names_the_refusal(
    monkeypatch, caplog
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = {"claude-sonnet-5-5": {"supports_sampling_params": False}}
    caplog.set_level(logging.WARNING)

    litellm_chat_model.LiteLLMChatModel(model_name="claude-sonnet-5-5", temperature=0.0)

    messages = [record.message for record in caplog.records]
    assert any("does not accept temperature" in message for message in messages)
    assert not any("only supports temperature=1" in message for message in messages)


@pytest.mark.parametrize(
    "model_name",
    [
        "claude-sonnet-5-5",
        "anthropic/claude-sonnet-5-5",
        "bedrock/us.anthropic.claude-sonnet-5-5",
        "bedrock/converse/us.anthropic.claude-sonnet-5-5",
        "openrouter/anthropic/claude-sonnet-5-5",
    ],
)
def test_litellm_chat_model__model_map_refuses_sampling__sampling_params_dropped(
    monkeypatch, model_name
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = {
        "claude-sonnet-5-5": {"supports_sampling_params": False},
        "us.anthropic.claude-sonnet-5-5": {"supports_sampling_params": False},
    }

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name, temperature=0.0)
    model.generate_string("hello", top_p=0.9, top_k=5, max_tokens=10)

    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs
    assert "top_p" not in kwargs
    assert "top_k" not in kwargs
    assert kwargs["max_tokens"] == 10


def test_litellm_chat_model__route_listed_without_the_flag__sampling_params_kept(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = {
        "claude-sonnet-5-5": {"supports_sampling_params": False},
        "perplexity/anthropic/claude-sonnet-5-5": {"litellm_provider": "perplexity"},
    }

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="perplexity/anthropic/claude-sonnet-5-5", temperature=0.0
    )
    model.generate_string("hello")

    _, _, kwargs = stub._calls[-1]
    assert kwargs["temperature"] == 0.0


# Shaped like the map bundled with LiteLLM 1.85.0: Opus 4.7 is listed without
# `supports_sampling_params`, Opus 5 and Sonnet 5 are not listed.
_MODEL_MAP_WITHOUT_SAMPLING_FLAG = {
    "claude-opus-4-7": {"litellm_provider": "anthropic"},
    "us.anthropic.claude-opus-4-7": {"litellm_provider": "bedrock_converse"},
    "vertex_ai/claude-opus-4-7@default": {
        "litellm_provider": "vertex_ai-anthropic_models"
    },
    "perplexity/anthropic/claude-opus-4-7": {"litellm_provider": "perplexity"},
    "claude-opus-4-6": {"litellm_provider": "anthropic"},
    "claude-sonnet-4-6": {"litellm_provider": "anthropic"},
    "us.anthropic.claude-sonnet-4-6": {"litellm_provider": "bedrock_converse"},
    "claude-haiku-4-5": {"litellm_provider": "anthropic"},
}


@pytest.mark.parametrize(
    "model_name",
    [
        "claude-opus-4-7",
        "anthropic/claude-opus-4-7",
        "bedrock/us.anthropic.claude-opus-4-7",
        "bedrock/converse/us.anthropic.claude-opus-4-7",
        "vertex_ai/claude-opus-4-7@default",
        "anthropic/claude-opus-5",
        "bedrock/global.anthropic.claude-opus-5",
        "azure_ai/claude-sonnet-5",
    ],
)
def test_litellm_chat_model__direct_claude_route_without_the_flag__sampling_params_dropped(
    monkeypatch, model_name
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = _MODEL_MAP_WITHOUT_SAMPLING_FLAG

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)
    model.generate_chat_completion(
        messages=[{"role": "user", "content": "hello"}],
        temperature=0,
        top_p=0.9,
        top_k=5,
        max_tokens=10,
    )

    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs
    assert "top_p" not in kwargs
    assert "top_k" not in kwargs
    assert kwargs["max_tokens"] == 10


@pytest.mark.parametrize(
    "model_name",
    [
        "claude-opus-4-6",
        "anthropic/claude-sonnet-4-6",
        "bedrock/us.anthropic.claude-sonnet-4-6",
        "claude-haiku-4-5",
        "perplexity/anthropic/claude-opus-4-7",
    ],
)
def test_litellm_chat_model__earlier_claude_or_aggregator_without_the_flag__sampling_params_kept(
    monkeypatch, model_name
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = _MODEL_MAP_WITHOUT_SAMPLING_FLAG

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)
    model.generate_chat_completion(
        messages=[{"role": "user", "content": "hello"}], temperature=0, top_p=0.9
    )

    _, _, kwargs = stub._calls[-1]
    assert kwargs["temperature"] == 0
    assert kwargs["top_p"] == 0.9


def test_litellm_chat_model__model_map_accepts_sampling__name_not_consulted(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = {"claude-opus-5": {"supports_sampling_params": True}}

    model = litellm_chat_model.LiteLLMChatModel(model_name="anthropic/claude-opus-5")
    model.generate_string("hello", temperature=0.0)

    _, _, kwargs = stub._calls[-1]
    assert kwargs["temperature"] == 0.0


def test_litellm_chat_model__model_map_has_no_sampling_flag__sampling_params_kept(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch)
    stub.model_cost = {"claude-sonnet-4-6": {"litellm_provider": "anthropic"}}

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-sonnet-4-6", temperature=0.0
    )
    model.generate_string("hello", top_p=0.9)

    _, _, kwargs = stub._calls[-1]
    assert kwargs["temperature"] == 0.0
    assert kwargs["top_p"] == 0.9


_READ_TOOL = {
    "type": "function",
    "function": {"name": "read", "parameters": {"type": "object"}},
}


@pytest.mark.parametrize(
    "model_name, call_kwargs, litellm_version, warns",
    [
        ("gpt-6-luna", {}, "1.100.0", True),
        ("openai/gpt-5.4-mini", {"reasoning_effort": "low"}, "1.96.0", True),
        ("gpt-6-luna", {}, "1.101.0", False),
        ("gpt-6-luna", {"reasoning_effort": "none"}, "1.100.0", False),
        ("gpt-5.1", {}, "1.100.0", False),
        ("gpt-5-mini", {}, "1.100.0", False),
    ],
)
def test_litellm_chat_model__gpt_5_4_plus_tools__warns_only_when_litellm_cannot_route(
    monkeypatch, caplog, model_name, call_kwargs, litellm_version, warns
):
    stub = _install_litellm_stub(monkeypatch, supported_params=["reasoning_effort"])
    monkeypatch.setattr(
        litellm_chat_model.importlib.metadata, "version", lambda _: litellm_version
    )
    caplog.set_level(logging.WARNING)

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)
    replies = [
        model.generate_chat_completion(
            messages=[{"role": "user", "content": "hi"}],
            tools=[_READ_TOOL],
            **call_kwargs,
        )
        for _ in range(2)
    ]

    warnings_logged = [
        record
        for record in caplog.records
        if record.name == litellm_chat_model.LOGGER.name
        and "Responses API" in record.message
    ]
    assert len(warnings_logged) == (1 if warns else 0)
    assert [reply["content"] for reply in replies] == ["ok", "ok"]
    for called_model, _, kwargs in stub._calls:
        assert called_model == model_name
        assert kwargs["tools"] == [_READ_TOOL]
        assert kwargs.get("reasoning_effort") == call_kwargs.get("reasoning_effort")


@pytest.mark.parametrize(
    "read_version",
    [
        pytest.param(
            lambda _: (_ for _ in ()).throw(
                litellm_chat_model.importlib.metadata.PackageNotFoundError("litellm")
            ),
            id="no-metadata",
        ),
        pytest.param(lambda _: "1.101.0rc1", id="not-semver"),
    ],
)
def test_litellm_chat_model__unreadable_litellm_version__request_still_sent(
    monkeypatch, caplog, read_version
):
    stub = _install_litellm_stub(monkeypatch, supported_params=["reasoning_effort"])
    monkeypatch.setattr(litellm_chat_model.importlib.metadata, "version", read_version)
    caplog.set_level(logging.WARNING)

    model = litellm_chat_model.LiteLLMChatModel(model_name="gpt-6-luna")
    reply = model.generate_chat_completion(
        messages=[{"role": "user", "content": "hi"}], tools=[_READ_TOOL]
    )

    assert reply["content"] == "ok"
    assert len(stub._calls) == 1
    assert not [
        record for record in caplog.records if "Responses API" in record.message
    ]


def test_litellm_stub_survives_the_real_integration_having_been_imported(
    monkeypatch, caplog
):
    """The two tests above passed on their own and failed inside the full suite.

    `LiteLLMChatModel.__init__` reaches the tracking decorator with
    `import opik.integrations.litellm as litellm_integration`, and that binds
    through `opik.integrations`' own `litellm` attribute rather than through
    `sys.modules`. The import system sets that attribute the first time anything
    in the process imports the real submodule, so a `sys.modules`-only stub was
    silently bypassed from that point on: the model wrapped `litellm.completion`
    in the *real* tracking decorator, which builds an `OpikConfig` on every call
    and logs about the test config path the `skip_local_configuration_file`
    fixture points at.

    The import below is the only thing this test adds over its neighbours, and it
    is what some earlier test in the same process was doing.
    """
    import opik.integrations.litellm  # noqa: F401

    stub = _install_litellm_stub(monkeypatch)

    # Both documented import forms resolve through the parent attribute, so both
    # are pinned here — the model below only exercises the first.
    from opik.integrations import litellm as from_import_form

    assert from_import_form is sys.modules["opik.integrations.litellm"], (
        "`from opik.integrations import litellm` did not resolve to the stub"
    )

    # `enable_litellm_models_monitoring` defaults to True, which is what makes
    # `track=True` reach the import at all. Pinned rather than relied on, so that
    # flipping the default would fail this test instead of making it vacuous.
    monkeypatch.setenv("OPIK_ENABLE_LITELLM_MODELS_MONITORING", "true")

    model = litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o", track=True)

    # The stub's `track_completion` hands the function straight back, so identity
    # is what tells the two decorators apart. `opik_tracked` does not: the real
    # decorator sets it on its own wrapper as well.
    assert model._litellm_completion is stub.completion, (
        "the real opik.integrations.litellm was used instead of the stub"
    )

    caplog.set_level(logging.WARNING)
    caplog.clear()
    model.generate_string("hello")

    assert stub._calls, "Expected completion to be invoked"
    assert not caplog.records


@pytest.mark.parametrize(
    "model_name",
    [
        "bedrock/converse/us.openai.gpt-6-sol",
        "bedrock/converse/global.openai.gpt-6-luna",
        "bedrock/us.openai.gpt-6-astra",
        "bedrock/us.openai.gpt-5.6-sol",
        "bedrock_mantle/openai.gpt-6-sol",
    ],
)
@pytest.mark.parametrize("temperature", [0.0, 1.0])
def test_litellm_chat_model_drops_temperature_for_bedrock_openai_gpt(
    monkeypatch, model_name, temperature
):
    # Bedrock Converse rejects the temperature field for GPT-5.x / GPT-6 at any
    # value, so even temperature=1 must not be forwarded.
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(
        model_name=model_name,
        temperature=temperature,
    )
    model.generate_string("hello")

    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert "temperature" not in kwargs


def test_litellm_chat_model_keeps_temperature_for_bedrock_gpt_oss(monkeypatch):
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="bedrock/converse/openai.gpt-oss-120b-1:0",
        temperature=0.0,
    )
    model.generate_string("hello")

    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert kwargs.get("temperature") == 0.0


def test_litellm_chat_model_drops_seed_when_provider_does_not_support(
    monkeypatch, caplog
):
    """`seed` is an OpenAI-shape param; Anthropic (and a handful of
    other providers) reject it with `UnsupportedParamsError` rather
    than ignoring it. The native `AnthropicChatModel` silently filters
    it; this test pins the same behavior on the LiteLLM path so callers
    that pass `seed` (e.g. the agentic judge integration tests for
    reproducibility) don't blow up when the underlying provider is
    Anthropic.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        # Mirror Anthropic's litellm-reported support: no `seed`.
        supported_params=["temperature", "response_format", "tools", "tool_choice"],
    )

    caplog.set_level(
        logging.DEBUG, logger="opik.evaluation.models.litellm.litellm_chat_model"
    )
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        seed=42,
        temperature=0.0,
    )

    model.generate_string("hello")

    # Public observable: the outbound litellm.completion call. `seed`
    # must be filtered out; `temperature` must survive.
    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert "seed" not in kwargs
    assert kwargs.get("temperature") == 0.0


def test_litellm_chat_model_drops_reasoning_effort_for_anthropic_when_temperature_conflicts(
    monkeypatch, caplog
):
    """LiteLLM translates OpenAI-shape `reasoning_effort` into the
    Anthropic-specific `thinking` parameter; with thinking enabled,
    Anthropic requires `temperature == 1`. Callers that set a
    deterministic `temperature` (the agentic loop's default, plus
    most reproducibility-sensitive callers) hit a 400 from the
    provider. The drop only fires when the conflict is real — i.e.
    when temperature is explicitly set to a non-1 value — so callers
    who opt into both keep extended thinking. See the
    `_keeps_reasoning_effort_when_temperature_is_one` counterpart.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        # LiteLLM reports `reasoning_effort` as supported for
        # Anthropic — that's exactly why the generic
        # supported_params filter doesn't catch it.
        supported_params=[
            "temperature",
            "response_format",
            "reasoning_effort",
            "tools",
            "tool_choice",
        ],
    )

    caplog.set_level(
        logging.DEBUG, logger="opik.evaluation.models.litellm.litellm_chat_model"
    )
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="low",
        temperature=0.0,
    )

    model.generate_string("hello")

    _, _, kwargs = stub._calls[-1]
    # The actual call to `litellm.completion` is what matters: the
    # conflict-resolution pass must strip `reasoning_effort` from the
    # outbound request even though it was set at construction time.
    # `temperature` is preserved because it's the half of the conflict
    # that survives, and the provider needs it to know the request is
    # in deterministic mode.
    assert "reasoning_effort" not in kwargs
    assert kwargs.get("temperature") == 0.0


def test_litellm_chat_model_drops_reasoning_effort_for_bare_claude_when_temperature_conflicts(
    monkeypatch,
):
    # Same drop must trigger for the bare `claude-...` form too,
    # matching `model_name_helper.is_anthropic_model`'s predicate.
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "response_format", "reasoning_effort"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="claude-sonnet-4-6",
        reasoning_effort="low",
        temperature=0.5,
    )

    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    assert "reasoning_effort" not in kwargs


def test_litellm_chat_model_drops_reasoning_effort_when_temperature_is_per_call_only(
    monkeypatch,
):
    """Cross-source conflict — `reasoning_effort` from constructor,
    `temperature=0` from the per-call kwargs (the agentic judge loop's
    pattern). The conflict-resolution pass must run on the merged
    effective dict so it catches conflicts whose two halves come from
    different sources. The per-source `_remove_unnecessary_not_supported_params`
    by itself couldn't see this — at constructor time it never saw the
    per-call temperature, and at call time it never sees the
    constructor-time reasoning_effort.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "response_format", "reasoning_effort"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="low",
    )

    # Per-call temperature=0 (the agentic judge loop's hardcoded pin)
    # is the half of the conflict that lives outside `_completion_kwargs`.
    model.generate_string("hello", temperature=0)
    _, _, kwargs = stub._calls[-1]
    assert "reasoning_effort" not in kwargs


def test_litellm_chat_model_keeps_reasoning_effort_when_temperature_is_string_one(
    monkeypatch,
):
    """`temperature` can arrive as a string ("1", "1.0") and LiteLLM
    coerces it before the API call. The conflict-resolution pass must
    coerce the same way before comparing, otherwise it'd drop
    `reasoning_effort` on a caller who legitimately opted into
    thinking via a stringy temperature.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    for stringy_one in ("1", "1.0", " 1 "):
        model = litellm_chat_model.LiteLLMChatModel(
            model_name="anthropic/claude-haiku-4-5",
            reasoning_effort="low",
            temperature=stringy_one,
        )
        model.generate_string("hello")
        _, _, kwargs = stub._calls[-1]
        assert kwargs.get("reasoning_effort") == "low", (
            f"temperature={stringy_one!r} should coerce to 1.0 and "
            f"preserve reasoning_effort; got kwargs={kwargs}"
        )


def test_litellm_chat_model_drops_reasoning_effort_when_temperature_is_string_non_one(
    monkeypatch,
):
    # Counterpart: stringy non-1 values must still trigger the drop.
    # Otherwise stringy callers would bypass conflict detection
    # entirely.
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="low",
        temperature="0.5",
    )
    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    assert "reasoning_effort" not in kwargs


def test_litellm_chat_model_keeps_reasoning_effort_when_temperature_is_non_numeric(
    monkeypatch,
):
    """Coercion failure ("unknown" type) is treated as "don't drop" —
    a non-numeric temperature is the provider's problem to surface,
    and we shouldn't compound the error by also silently dropping
    `reasoning_effort`.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="low",
        temperature="not-a-number",
    )
    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    # `reasoning_effort` stays — the provider will surface the bad
    # temperature shape on its own.
    assert kwargs.get("reasoning_effort") == "low"


def test_litellm_chat_model_drops_reasoning_effort_when_reasoning_effort_is_per_call_only(
    monkeypatch,
):
    """Mirror of the previous test — the other cross-source ordering:
    `temperature` from the constructor, `reasoning_effort` arriving
    per-call. Without the merged-dict check this would slip past:
    constructor `_remove_unnecessary_not_supported_params` saw only
    `temperature`, per-call `_remove_unnecessary_not_supported_params`
    saw only `reasoning_effort`, neither was the conflict pair.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "response_format", "reasoning_effort"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        temperature=0,
    )

    model.generate_string("hello", reasoning_effort="low")
    _, _, kwargs = stub._calls[-1]
    assert "reasoning_effort" not in kwargs


def test_litellm_chat_model_keeps_reasoning_effort_for_anthropic_when_temperature_is_one(
    monkeypatch,
):
    """Opt-in path for Anthropic extended thinking: explicit
    `temperature=1` plus `reasoning_effort=...` keeps both. The
    `thinking` mode LiteLLM enables under the hood is compatible with
    `temperature=1`, so the drop must not fire.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="medium",
        temperature=1,
    )

    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    # Both must reach the outbound call — that's the opt-in shape for
    # Anthropic extended thinking.
    assert kwargs.get("reasoning_effort") == "medium"
    assert kwargs.get("temperature") == 1


def test_litellm_chat_model_keeps_reasoning_effort_for_anthropic_when_temperature_omitted(
    monkeypatch,
):
    """When `temperature` isn't set explicitly, Anthropic defaults to
    1 server-side, which doesn't conflict with thinking mode. The
    drop must not fire under that signal-absent state.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="anthropic/claude-haiku-4-5",
        reasoning_effort="low",
    )

    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    # `reasoning_effort` must reach the outbound call; `temperature`
    # was never set, so it must not appear either (Anthropic defaults
    # to 1 server-side).
    assert kwargs.get("reasoning_effort") == "low"
    assert "temperature" not in kwargs


def test_litellm_chat_model_keeps_reasoning_effort_for_openai(monkeypatch):
    """Counterpart to the Anthropic drop tests: for OpenAI (and any
    other provider whose litellm support doesn't translate
    `reasoning_effort` into a conflicting param), the value must
    round-trip so determinism + reasoning callers keep working.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "reasoning_effort", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-5-mini",
        reasoning_effort="low",
    )

    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    assert kwargs.get("reasoning_effort") == "low"


@pytest.mark.parametrize(
    "model_name,expected",
    [("gpt-6-luna", True), ("ollama/qwen2.5:1.5b", False)],
)
def test_litellm_chat_model__supported_features__reasoning_effort_follows_the_model_map(
    monkeypatch, model_name, expected
):
    stub = _install_litellm_stub(monkeypatch)
    stub.supports_reasoning = lambda model: model == "gpt-6-luna"

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)

    assert model.supported_features.reasoning_effort is expected


def test_litellm_chat_model__model_map_lookup_fails__no_reasoning_effort(monkeypatch):
    stub = _install_litellm_stub(monkeypatch)

    def supports_reasoning(model):
        raise Exception(f"This model isn't mapped yet. model={model}")

    stub.supports_reasoning = supports_reasoning

    model = litellm_chat_model.LiteLLMChatModel(model_name="my-local-model")

    assert model.supported_features.reasoning_effort is False


@pytest.mark.parametrize(
    "model_name,expected",
    [
        ("gemini/gemini-2.5-flash", False),
        ("vertex_ai/gemini-2.0-flash-001", False),
        ("gemini/gemini-1.5-pro", False),
        ("vertex_ai/gemini-3.5-flash", True),
        ("gpt-6-luna", True),
        ("claude-haiku-4-5", True),
    ],
)
def test_litellm_chat_model__supported_features__response_format_with_tools_refused_before_gemini_3(
    monkeypatch, model_name, expected
):
    _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(model_name=model_name)

    assert model.supported_features.response_format_with_tools is expected


@pytest.mark.parametrize(
    "supported_params,expected",
    [
        (["logprobs", "top_logprobs"], True),
        (["logprobs"], False),
        (["temperature"], False),
    ],
)
def test_litellm_chat_model__supported_features__logprobs_follow_the_model_map(
    monkeypatch, supported_params, expected
):
    _install_litellm_stub(monkeypatch, supported_params=supported_params)

    model = litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o")

    assert model.supported_features.logprobs is expected


def _install_refusing_litellm_stub(monkeypatch, error_text):
    stub = _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs"]
    )

    def completion(model, messages, **kwargs):
        raise RuntimeError(error_text)

    async def acompletion(model, messages, **kwargs):
        raise RuntimeError(error_text)

    stub.completion = completion
    stub.acompletion = acompletion


_LOGPROBS_REFUSAL = "VertexAIException - Logprobs is not supported for this model"


def test_litellm_chat_model__provider_refuses_sent_logprobs__unsupported_parameter_error(
    monkeypatch,
):
    from opik import exceptions

    _install_refusing_litellm_stub(monkeypatch, _LOGPROBS_REFUSAL)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="vertex_ai/gemini-3.5-flash-lite"
    )

    with pytest.raises(exceptions.UnsupportedParameterError) as exc_info:
        model.generate_provider_response(
            messages=[{"role": "user", "content": "hi"}],
            logprobs=True,
            top_logprobs=20,
            __opik_retries=1,
        )

    assert exc_info.value.param == "logprobs"


@pytest.mark.asyncio
async def test_litellm_chat_model__provider_refuses_sent_logprobs_async__unsupported_parameter_error(
    monkeypatch,
):
    from opik import exceptions

    _install_refusing_litellm_stub(monkeypatch, _LOGPROBS_REFUSAL)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="vertex_ai/gemini-3.5-flash-lite"
    )

    with pytest.raises(exceptions.UnsupportedParameterError) as exc_info:
        await model.agenerate_provider_response(
            messages=[{"role": "user", "content": "hi"}],
            logprobs=True,
            top_logprobs=20,
            __opik_retries=1,
        )

    assert exc_info.value.param == "logprobs"


@pytest.mark.parametrize(
    "sent_kwargs,error_text",
    [
        ({"logprobs": True, "top_logprobs": 20}, "RateLimitError: slow down"),
        ({}, _LOGPROBS_REFUSAL),
    ],
)
def test_litellm_chat_model__error_is_not_a_refusal_of_a_sent_param__raised_unchanged(
    monkeypatch, sent_kwargs, error_text
):
    _install_refusing_litellm_stub(monkeypatch, error_text)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="vertex_ai/gemini-3.5-flash-lite"
    )

    with pytest.raises(RuntimeError, match=error_text):
        model.generate_provider_response(
            messages=[{"role": "user", "content": "hi"}],
            __opik_retries=1,
            **sent_kwargs,
        )


def test_litellm_chat_model_keeps_seed_when_provider_supports_it(monkeypatch):
    """Counterpart to the drop test: when `seed` IS in the provider's
    supported set (e.g. OpenAI), it must round-trip through to the
    completion call so determinism still works on providers that
    honor it.
    """
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["temperature", "seed", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-4o-mini",
        seed=42,
    )

    model.generate_string("hello")
    _, _, kwargs = stub._calls[-1]
    assert kwargs.get("seed") == 42


def test_litellm_chat_model_drops_top_logprobs_for_dashscope(
    monkeypatch,
):
    stub = _install_litellm_stub(
        monkeypatch,
        supported_params=["logprobs", "top_logprobs", "response_format"],
    )

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="dashscope/qwen-flash",
        logprobs=True,
        top_logprobs=10,
    )

    model.generate_string("hello")

    # top_logprobs should not be forwarded to the provider (public
    # observable — what `litellm.completion` actually receives).
    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert "top_logprobs" not in kwargs


def test_geval_passes_logprobs_only_when_supported(monkeypatch):
    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )

    captured = {}

    @contextmanager
    def fake_get_provider_response(model_provider, messages, **kwargs):
        captured["kwargs"] = kwargs
        yield SimpleNamespace(
            choices=[
                {
                    "message": {"content": json.dumps({"score": 10, "reason": "ok"})},
                    "logprobs": {
                        "content": [
                            {},
                            {},
                            {},
                            {
                                "top_logprobs": [
                                    {"token": "10", "logprob": 0.0},
                                ],
                                "token": "10",
                            },
                        ]
                    },
                }
            ]
        )

    monkeypatch.setattr(base_model, "get_provider_response", fake_get_provider_response)

    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="gpt-4o",
    )
    metric.score("{}")

    assert captured["kwargs"]["logprobs"] is True
    assert captured["kwargs"]["top_logprobs"] == 20

    # Now simulate model without logprob support
    _install_litellm_stub(monkeypatch, supported_params=["response_format"])
    captured.clear()

    @contextmanager
    def fake_response_no_logprobs(model_provider, messages, **kwargs):
        captured["kwargs"] = kwargs
        yield SimpleNamespace(
            choices=[
                SimpleNamespace(
                    message=SimpleNamespace(
                        content=json.dumps({"score": 10, "reason": "ok"})
                    )
                )
            ]
        )

    monkeypatch.setattr(base_model, "get_provider_response", fake_response_no_logprobs)

    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="gpt-5-nano",
    )

    # Even if litellm claims logprob support, gpt-5 should drop them
    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    captured.clear()

    monkeypatch.setattr(base_model, "get_provider_response", fake_response_no_logprobs)

    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="gpt-5-nano",
    )
    metric.score("{}")

    assert "logprobs" not in captured["kwargs"]
    assert "top_logprobs" not in captured["kwargs"]


@pytest.mark.asyncio
async def test_litellm_chat_model_agenerate_string_supports_dict_choices(monkeypatch):
    _install_litellm_stub(monkeypatch)

    captured_kwargs = {}

    @asynccontextmanager
    async def fake_aget_provider_response(model_provider, messages, **kwargs):
        captured_kwargs["messages"] = messages
        yield SimpleNamespace(
            choices=[
                {
                    "message": {"content": "async-ok"},
                    "logprobs": None,
                }
            ]
        )

    monkeypatch.setattr(
        base_model, "aget_provider_response", fake_aget_provider_response
    )

    model = litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o")

    result = await model.agenerate_string(input="hello async")

    assert result == "async-ok"
    assert captured_kwargs["messages"][0]["content"] == "hello async"


def test_models_factory_track_parameter_creates_separate_instances(monkeypatch):
    """Test that track parameter creates separate cached instances."""
    _install_litellm_stub(monkeypatch)

    # Get model with track=True
    model_tracked = models_factory.get("gpt-4o", track=True)
    # Get model with track=False
    model_untracked = models_factory.get("gpt-4o", track=False)
    # Get another model with track=True (should reuse first)
    model_tracked_2 = models_factory.get("gpt-4o", track=True)

    # track=True and track=False should create separate instances
    assert model_tracked is not model_untracked
    # Same track value should reuse cached instance
    assert model_tracked is model_tracked_2


class TestParseAssistantMessage:
    def _wrap(self, message):
        return SimpleNamespace(choices=[{"message": message}])

    def test_returns_content_when_present(self):
        message = response_parser.parse_assistant_message(
            self._wrap({"content": "hello"})
        )
        assert message == {"role": "assistant", "content": "hello"}

    def test_raises_when_no_content_and_no_tool_calls(self):
        from opik import exceptions

        with pytest.raises(exceptions.BaseLLMError):
            response_parser.parse_assistant_message(self._wrap({"content": None}))

    def test_parse_assistant_message__refusal_field_set__refusal_error_not_empty_response(
        self,
    ):
        from opik import exceptions

        # OpenAI structured outputs: content is None, the refusal text is in
        # ``refusal``. Retrying gets the same refusal, so it is not an empty
        # response.
        with pytest.raises(exceptions.BaseLLMError) as exc_info:
            response_parser.parse_assistant_message(
                self._wrap({"content": None, "refusal": "I can't help with that."})
            )

        # EmptyLLMResponseError is retried as transient; a refusal must not be.
        assert not isinstance(exc_info.value, exceptions.EmptyLLMResponseError)
        assert "I can't help with that." in str(exc_info.value)

    def test_parse_assistant_message__object_message_with_refusal__refusal_error(self):
        from opik import exceptions

        response = SimpleNamespace(
            choices=[
                SimpleNamespace(
                    message=SimpleNamespace(
                        content=None,
                        tool_calls=None,
                        refusal="I can't help with that.",
                    ),
                    finish_reason="stop",
                )
            ]
        )

        with pytest.raises(exceptions.LLMRefusalError):
            response_parser.parse_assistant_message(response)

    def test_parse_assistant_message__litellm_below_1_106_refusal_in_provider_specific_fields__refusal_error(
        self,
    ):
        from litellm.types.utils import Message, ModelResponse

        from opik import exceptions

        # litellm < 1.106 (what Opik installs) leaves ``message.refusal`` unset
        # and moves the refusal text to ``provider_specific_fields``.
        response = ModelResponse(
            model="gpt-4o-mini",
            choices=[
                {
                    "index": 0,
                    "finish_reason": "stop",
                    "message": Message(
                        content=None,
                        role="assistant",
                        provider_specific_fields={"refusal": "I can't help with that."},
                    ),
                }
            ],
        )

        with pytest.raises(exceptions.LLMRefusalError) as exc_info:
            response_parser.parse_assistant_message(response)

        assert "I can't help with that." in str(exc_info.value)

    def test_falls_back_to_structured_output_tool_call(self):
        message = response_parser.parse_assistant_message(
            self._wrap(
                {
                    "content": None,
                    "tool_calls": [
                        {
                            "id": "call_synthetic",
                            "function": {
                                "name": "json_tool_call",
                                "arguments": '{"assertion_1": {"score": true, "reason": "ok", "confidence": 0.9}}',
                            },
                        }
                    ],
                }
            )
        )
        assert '"assertion_1"' in message["content"]
        assert "tool_calls" not in message

    def test_falls_back_to_structured_output_tool_call_from_object_message(self):
        message = response_parser.parse_assistant_message(
            self._wrap(
                SimpleNamespace(
                    content=None,
                    tool_calls=[
                        SimpleNamespace(
                            id="call_synthetic",
                            function=SimpleNamespace(
                                name="json_tool_call",
                                arguments='{"score": true}',
                            ),
                        )
                    ],
                )
            )
        )
        assert message["content"] == '{"score": true}'
        assert "tool_calls" not in message

    def test_surfaces_real_tool_calls_alongside_text(self):
        message = response_parser.parse_assistant_message(
            self._wrap(
                {
                    "content": "looking that up",
                    "tool_calls": [
                        {
                            "id": "call_123",
                            "function": {
                                "name": "web_search",
                                "arguments": '{"query": "capital of France"}',
                            },
                        }
                    ],
                }
            )
        )
        assert message["content"] == "looking that up"
        assert message["tool_calls"] == [
            {
                "id": "call_123",
                "type": "function",
                "function": {
                    "name": "web_search",
                    "arguments": '{"query": "capital of France"}',
                },
            }
        ]

    def test_skips_synthetic_tool_call_when_listed_alongside_real_ones(self):
        message = response_parser.parse_assistant_message(
            self._wrap(
                {
                    "content": None,
                    "tool_calls": [
                        {
                            "id": "synth",
                            "function": {
                                "name": "json_tool_call",
                                "arguments": '{"score": 5}',
                            },
                        },
                        {
                            "id": "call_real",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city": "Paris"}',
                            },
                        },
                    ],
                }
            )
        )
        assert message["content"] == '{"score": 5}'
        assert message["tool_calls"] == [
            {
                "id": "call_real",
                "type": "function",
                "function": {
                    "name": "get_weather",
                    "arguments": '{"city": "Paris"}',
                },
            }
        ]

    def test_prefers_content_over_synthetic_tool_call_arguments(self):
        message = response_parser.parse_assistant_message(
            self._wrap(
                {
                    "content": "direct content",
                    "tool_calls": [
                        {
                            "id": "synth",
                            "function": {
                                "name": "json_tool_call",
                                "arguments": "should not use this",
                            },
                        }
                    ],
                }
            )
        )
        assert message["content"] == "direct content"
        assert "tool_calls" not in message


@pytest.mark.parametrize(
    "track,expected_calls",
    [
        (False, 0),
        (True, 2),  # Once for completion, once for acompletion
    ],
)
def test_litellm_chat_model_track_parameter_controls_monitoring(
    monkeypatch, track, expected_calls
):
    """Test that track parameter controls LiteLLM monitoring when globally enabled."""
    _install_litellm_stub(monkeypatch)
    monkeypatch.setenv("OPIK_ENABLE_LITELLM_MODELS_MONITORING", "true")

    # Track which decorator was used
    decorator_calls = 0

    def mock_track_completion(project_name=None):
        def decorator(func):
            nonlocal decorator_calls
            decorator_calls += 1
            return func

        return decorator

    # Patch the function on the actual module. Replacing the `sys.modules`
    # entry isn't enough because `import opik.integrations.litellm as X`
    # resolves via the `opik.integrations` package attribute, which still
    # points at the real module once it has been imported earlier in the
    # suite (e.g. by any LLM-judge metric default-model instantiation).
    import opik.integrations.litellm as _real_litellm_integration

    monkeypatch.setattr(
        _real_litellm_integration, "track_completion", mock_track_completion
    )

    # Create model with specified track value
    litellm_chat_model.LiteLLMChatModel(model_name="gpt-4o", track=track)

    # Verify that track_completion decorator was applied the expected number of times
    assert decorator_calls == expected_calls


def test_litellm_chat_model__no_explicit_timeout__connect_and_read_bounded(monkeypatch):
    """Without these, litellm's 6000s default and internal retries apply."""
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(model_name="openai/gpt-4o-mini")
    model.generate_string("hello")

    assert stub._calls, "Expected completion to be invoked"
    _, _, kwargs = stub._calls[-1]
    assert (
        kwargs["timeout"].connect == litellm_chat_model.DEFAULT_CONNECT_TIMEOUT_SECONDS
    )
    assert kwargs["timeout"].read == litellm_chat_model.DEFAULT_READ_TIMEOUT_SECONDS
    assert kwargs["num_retries"] == litellm_chat_model.DEFAULT_NUM_RETRIES


def test_litellm_chat_model__explicit_timeout_and_retries__caller_values_win(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch)

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="openai/gpt-4o-mini",
        timeout=5.0,
        num_retries=2,
    )
    model.generate_string("hello")

    _, _, kwargs = stub._calls[-1]
    assert kwargs["timeout"] == 5.0
    assert kwargs["num_retries"] == 2


@pytest.mark.asyncio
async def test_litellm_chat_model__async_no_explicit_timeout__connect_and_read_bounded(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch)

    captured = {}

    async def acompletion(model, messages, **kwargs):
        captured.update(kwargs)
        return SimpleNamespace(
            choices=[SimpleNamespace(message=SimpleNamespace(content="ok"))]
        )

    stub.acompletion = acompletion

    model = litellm_chat_model.LiteLLMChatModel(model_name="openai/gpt-4o-mini")
    await model.agenerate_string("hello")

    assert (
        captured["timeout"].connect
        == litellm_chat_model.DEFAULT_CONNECT_TIMEOUT_SECONDS
    )
    assert captured["timeout"].read == litellm_chat_model.DEFAULT_READ_TIMEOUT_SECONDS
    assert captured["num_retries"] == litellm_chat_model.DEFAULT_NUM_RETRIES


def test_parse_assistant_message__object_choice_without_content__reports_finish_reason():
    from opik import exceptions
    from opik.evaluation.models.litellm import response_parser

    response = SimpleNamespace(
        model="anthropic/claude-haiku-4-5",
        choices=[
            SimpleNamespace(
                message=SimpleNamespace(content=None, tool_calls=None),
                finish_reason="stop",
            )
        ],
    )

    with pytest.raises(exceptions.EmptyLLMResponseError) as exc_info:
        response_parser.parse_assistant_message(response)

    assert "finish_reason='stop'" in str(exc_info.value)
    assert "OPENAI_API_KEY" not in str(exc_info.value)


_GEVAL_JSON_CHOICE = {"message": {"content": json.dumps({"score": 10, "reason": "ok"})}}


def test_geval__provider_refuses_logprobs__retried_once_without_them(monkeypatch):
    from opik import exceptions

    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    calls = []

    @contextmanager
    def fake_get_provider_response(model_provider, messages, **kwargs):
        calls.append(kwargs)
        if kwargs.get("logprobs"):
            raise exceptions.UnsupportedParameterError(
                "Logprobs is not supported for this model", param="logprobs"
            )
        yield SimpleNamespace(choices=[_GEVAL_JSON_CHOICE])

    monkeypatch.setattr(base_model, "get_provider_response", fake_get_provider_response)
    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="vertex_ai/gemini-3.5-flash-lite",
    )

    first = metric.score("{}")
    second = metric.score("{}")

    score_calls = [call for call in calls if call.get("response_format")]
    expected = score_result.ScoreResult(name=metric.name, value=1.0, reason="ok")
    assert first == expected
    assert second == expected
    assert [call.get("logprobs") for call in score_calls] == [True, None, None]


def test_geval__provider_error_not_about_logprobs__raised_without_retry(monkeypatch):
    from opik import exceptions

    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    calls = []

    @contextmanager
    def fake_get_provider_response(model_provider, messages, **kwargs):
        calls.append(kwargs)
        if kwargs.get("response_format"):
            raise exceptions.BaseLLMError("RateLimitError: slow down")
        yield SimpleNamespace(choices=[{"message": {"content": "steps"}}])

    monkeypatch.setattr(base_model, "get_provider_response", fake_get_provider_response)
    metric = g_eval.GEval(
        task_introduction="intro", evaluation_criteria="criteria", model="gpt-4o"
    )

    with pytest.raises(exceptions.BaseLLMError):
        metric.score("{}")
    assert len([call for call in calls if call.get("response_format")]) == 1


def test_geval__provider_refuses_another_param__raised_without_retry(monkeypatch):
    from opik import exceptions

    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    calls = []

    @contextmanager
    def fake_get_provider_response(model_provider, messages, **kwargs):
        calls.append(kwargs)
        if kwargs.get("response_format"):
            raise exceptions.UnsupportedParameterError(
                "seed is not supported", param="seed"
            )
        yield SimpleNamespace(choices=[{"message": {"content": "steps"}}])

    monkeypatch.setattr(base_model, "get_provider_response", fake_get_provider_response)
    metric = g_eval.GEval(
        task_introduction="intro", evaluation_criteria="criteria", model="gpt-4o"
    )

    with pytest.raises(exceptions.UnsupportedParameterError):
        metric.score("{}")
    assert len([call for call in calls if call.get("response_format")]) == 1


@pytest.mark.asyncio
async def test_geval__provider_refuses_logprobs_async__retried_once_without_them(
    monkeypatch,
):
    from opik import exceptions

    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    calls = []

    @asynccontextmanager
    async def fake_aget_provider_response(model_provider, messages, **kwargs):
        calls.append(kwargs)
        if kwargs.get("logprobs"):
            raise exceptions.UnsupportedParameterError(
                "Logprobs is not supported for this model", param="logprobs"
            )
        yield SimpleNamespace(choices=[_GEVAL_JSON_CHOICE])

    monkeypatch.setattr(
        base_model, "aget_provider_response", fake_aget_provider_response
    )
    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="vertex_ai/gemini-3.5-flash-lite",
    )

    result = await metric.ascore("{}")

    score_calls = [call for call in calls if call.get("response_format")]
    assert result == score_result.ScoreResult(name=metric.name, value=1.0, reason="ok")
    assert [call.get("logprobs") for call in score_calls] == [True, None]


@pytest.mark.asyncio
async def test_geval__concurrent_calls_refused_logprobs__each_retried_without_them(
    monkeypatch,
):
    from opik import exceptions

    _install_litellm_stub(
        monkeypatch, supported_params=["logprobs", "top_logprobs", "response_format"]
    )
    calls = []
    both_sent = asyncio.Event()

    @asynccontextmanager
    async def fake_aget_provider_response(model_provider, messages, **kwargs):
        calls.append(kwargs)
        if kwargs.get("logprobs"):
            if len([call for call in calls if call.get("logprobs")]) == 2:
                both_sent.set()
            await both_sent.wait()
            raise exceptions.UnsupportedParameterError(
                "Logprobs is not supported for this model", param="logprobs"
            )
        yield SimpleNamespace(choices=[_GEVAL_JSON_CHOICE])

    monkeypatch.setattr(
        base_model, "aget_provider_response", fake_aget_provider_response
    )
    metric = g_eval.GEval(
        task_introduction="intro",
        evaluation_criteria="criteria",
        model="vertex_ai/gemini-3.5-flash-lite",
    )
    await metric.allm_chain_of_thought()

    results = await asyncio.wait_for(
        asyncio.gather(metric.ascore("{}"), metric.ascore("{}")), timeout=5
    )

    expected = score_result.ScoreResult(name=metric.name, value=1.0, reason="ok")
    assert results == [expected, expected]
    score_calls = [call for call in calls if call.get("response_format")]
    assert [call.get("logprobs") for call in score_calls] == [True, True, None, None]


def _install_model_map(stub, verdicts):
    """LiteLLM's model map, answering `supports_<level>_reasoning_effort` per verdict for every model."""

    def get_model_info(model):
        return {
            f"supports_{level}_reasoning_effort": value
            for level, value in verdicts.items()
        }

    stub.get_model_info = get_model_info


def test_litellm_chat_model__effort_the_model_refuses__sends_the_nearest_it_takes(
    monkeypatch, caplog
):
    stub = _install_litellm_stub(monkeypatch, supported_params=["reasoning_effort"])
    # gpt-6-luna as LiteLLM maps it: no "minimal", "none" in its place.
    _install_model_map(stub, {"minimal": False, "none": True})

    caplog.set_level(logging.WARNING)
    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-6-luna", reasoning_effort="minimal"
    )

    assert any(
        "reasoning_effort=minimal" in record.message
        and "reasoning_effort=none" in record.message
        for record in caplog.records
    )

    # Said once, at construction; the calls send the level it takes, quietly.
    caplog.clear()
    model.generate_string("hello")
    model.generate_string("again")

    assert [kwargs["reasoning_effort"] for _, _, kwargs in stub._calls] == [
        "none",
        "none",
    ]
    assert not caplog.records


@pytest.mark.parametrize(
    ("verdicts", "asked", "sent"),
    [
        # gpt-5-nano as mapped: no "none", "minimal" is the least it does.
        ({"none": False, "minimal": True}, "none", "minimal"),
        # The map refuses the level and says nothing about its neighbours: the nearest one.
        ({"xhigh": False}, "xhigh", "high"),
        # The map says nothing: sent as asked.
        ({}, "minimal", "minimal"),
        # Not a level the map knows: sent as asked.
        ({"minimal": False}, "whatever", "whatever"),
    ],
)
def test_litellm_chat_model__reasoning_effort_follows_the_model_map(
    monkeypatch, verdicts, asked, sent
):
    stub = _install_litellm_stub(monkeypatch, supported_params=["reasoning_effort"])
    _install_model_map(stub, verdicts)

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-6-luna", reasoning_effort=asked
    )
    model.generate_string("hello")

    assert stub._calls[-1][2]["reasoning_effort"] == sent


def test_litellm_chat_model__model_the_map_does_not_know__sends_the_effort_as_asked(
    monkeypatch,
):
    stub = _install_litellm_stub(monkeypatch, supported_params=["reasoning_effort"])

    def get_model_info(model):
        raise Exception("This model isn't mapped yet")

    stub.get_model_info = get_model_info

    model = litellm_chat_model.LiteLLMChatModel(
        model_name="gpt-6-luna", reasoning_effort="minimal"
    )
    model.generate_string("hello")

    assert stub._calls[-1][2]["reasoning_effort"] == "minimal"
