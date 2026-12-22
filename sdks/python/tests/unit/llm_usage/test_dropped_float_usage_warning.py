import json
import os
import subprocess
import sys
import textwrap

import pydantic_core
import pytest

import opik
from opik import llm_usage, logging_messages, opik_context
from opik.api_objects import validation_helpers


@pytest.fixture(autouse=True)
def reset_once_per_process_flag(monkeypatch):
    monkeypatch.setattr(validation_helpers, "_dropped_float_usage_reported", False)


def _float_usage_warnings(capture_log):
    return [
        record
        for record in capture_log.records
        if record.msg == logging_messages.FLOAT_USAGE_VALUES_DROPPED
    ]


def _log_span_and_get_usage(fake_backend, usage, provider=None):
    client = opik.Opik()
    client.span(name="llm-call", type="llm", usage=usage, provider=provider)
    client.end()

    return fake_backend.trace_trees[0].spans[0].usage


def test_span__float_usage_of_unknown_provider__dropped_keys_warned_without_values(
    fake_backend, capture_log
):
    logged_usage = _log_span_and_get_usage(
        fake_backend, usage={"audio_seconds": 12.5, "video_seconds": 3, "images": 2.25}
    )

    assert logged_usage == {"original_usage.video_seconds": 3}
    [record] = _float_usage_warnings(capture_log)
    message = record.getMessage()
    assert "audio_seconds, images" in message
    assert "12.5" not in message
    assert "2.25" not in message


def test_span__float_usage_logged_many_times__warned_once_per_process(
    fake_backend, capture_log
):
    client = opik.Opik()
    for _ in range(3):
        client.span(name="llm-call", usage={"audio_seconds": 12.5})
    client.span(name="llm-call", usage={"other_seconds": 1.5})
    client.end()

    assert len(_float_usage_warnings(capture_log)) == 1


def test_span__nested_float_of_known_provider__warned_by_flattened_key(
    fake_backend, capture_log
):
    logged_usage = _log_span_and_get_usage(
        fake_backend,
        usage={
            "prompt_tokens": 10,
            "completion_tokens": 5,
            "total_tokens": 15,
            "tool_usage": {"search_seconds": 2.5},
        },
        provider="openai",
    )

    assert logged_usage["prompt_tokens"] == 10
    assert "original_usage.tool_usage.search_seconds" not in logged_usage
    [record] = _float_usage_warnings(capture_log)
    assert "tool_usage.search_seconds" in record.getMessage()


def test_span__typed_field_coerced_by_provider_model__not_warned(
    fake_backend, capture_log
):
    # OpenAI's usage model reads cached_tokens as an int, so 2.0 is kept as 2.
    logged_usage = _log_span_and_get_usage(
        fake_backend,
        usage={
            "prompt_tokens": 10,
            "completion_tokens": 5,
            "total_tokens": 15,
            "prompt_tokens_details": {"cached_tokens": 2.0},
        },
        provider="openai",
    )

    assert logged_usage["original_usage.prompt_tokens_details.cached_tokens"] == 2
    assert _float_usage_warnings(capture_log) == []


def test_span__integral_float_token_count__kept_and_not_warned(
    fake_backend, capture_log
):
    logged_usage = _log_span_and_get_usage(
        fake_backend, usage={"prompt_tokens": 12.0, "completion_tokens": 3}
    )

    assert logged_usage["prompt_tokens"] == 12
    assert _float_usage_warnings(capture_log) == []


def test_span__backend_format_usage_with_float__dropped_key_warned(
    fake_backend, capture_log
):
    logged_usage = _log_span_and_get_usage(
        fake_backend,
        usage={
            "original_usage.prompt_tokens": 3,
            "original_usage.audio_seconds": 1.5,
        },
        provider="openai",
    )

    assert logged_usage == {"original_usage.prompt_tokens": 3}
    [record] = _float_usage_warnings(capture_log)
    assert "original_usage.audio_seconds" in record.getMessage()


@pytest.mark.parametrize("provider", [None, "openai"])
def test_span__fractional_token_count_truncated__warned(
    fake_backend, capture_log, provider
):
    # The token count survives as an int, but 12.5 -> 12 loses part of it.
    logged_usage = _log_span_and_get_usage(
        fake_backend,
        usage={"prompt_tokens": 12.5, "completion_tokens": 3, "total_tokens": 15},
        provider=provider,
    )

    assert logged_usage["prompt_tokens"] == 12
    [record] = _float_usage_warnings(capture_log)
    message = record.getMessage()
    assert "prompt_tokens" in message
    assert "12.5" not in message


def test_span__opik_usage_with_float_extra__warned(fake_backend, capture_log):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "audio_seconds": 1.5}
    )

    logged_usage = _log_span_and_get_usage(fake_backend, usage=usage)

    assert "original_usage.audio_seconds" not in logged_usage
    [record] = _float_usage_warnings(capture_log)
    message = record.getMessage()
    assert "audio_seconds" in message
    assert "1.5" not in message


def test_span__opik_usage_with_int_values__not_warned(fake_backend, capture_log):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "video_seconds": 8}
    )

    logged_usage = _log_span_and_get_usage(fake_backend, usage=usage)

    assert logged_usage["original_usage.video_seconds"] == 8
    assert _float_usage_warnings(capture_log) == []


@pytest.mark.parametrize(
    "usage",
    [
        None,
        {"prompt_tokens": 3, "completion_tokens": 2, "total_tokens": 5},
        {"video_duration_seconds": 8},
        {"flag": True},
    ],
)
def test_span__no_float_usage__not_warned(fake_backend, capture_log, usage):
    client = opik.Opik()
    client.span(name="llm-call", usage=usage, provider="openai")
    client.end()

    assert _float_usage_warnings(capture_log) == []


@pytest.mark.parametrize(
    "dump_error",
    [pydantic_core.PydanticSerializationError("cycle"), RuntimeError("bug")],
)
def test_span__provider_usage_cannot_be_dumped__span_logged_without_warning(
    fake_backend, capture_log, monkeypatch, dump_error
):
    usage = llm_usage.build_opik_usage_from_unknown_provider(
        {"prompt_tokens": 3, "completion_tokens": 2, "audio_seconds": 1.5}
    )

    def fail_dump(*args, **kwargs):
        raise dump_error

    monkeypatch.setattr(type(usage.provider_usage), "model_dump", fail_dump)

    logged_usage = _log_span_and_get_usage(fake_backend, usage=usage)

    assert logged_usage["prompt_tokens"] == 3
    assert _float_usage_warnings(capture_log) == []


MIXED_KEY_USAGE = {"audio_seconds": 12.5, 3: 4, 7: 1.5}


def _unknown_usage_parse_errors(capture_log):
    return [
        record
        for record in capture_log.records
        if record.getMessage().startswith(
            "Failed to parse token usage of an unknown provider"
        )
    ]


def test_span__usage_with_non_string_keys__span_logged_and_float_keys_warned(
    fake_backend, capture_log
):
    logged_usage = _log_span_and_get_usage(fake_backend, usage=MIXED_KEY_USAGE)

    assert logged_usage is None
    assert len(_unknown_usage_parse_errors(capture_log)) == 1
    [record] = _float_usage_warnings(capture_log)
    assert "7, audio_seconds" in record.getMessage()


def test_update_current_span__usage_with_non_string_keys__function_and_span_unaffected(
    fake_backend, capture_log
):
    @opik.track(type="llm")
    def llm_call():
        opik_context.update_current_span(usage=MIXED_KEY_USAGE)
        return "done"

    assert llm_call() == "done"
    opik.flush_tracker()

    [llm_span] = fake_backend.trace_trees[0].spans
    assert llm_span.name == "llm_call"
    assert llm_span.usage is None
    assert len(_unknown_usage_parse_errors(capture_log)) == 1
    [record] = _float_usage_warnings(capture_log)
    assert "7, audio_seconds" in record.getMessage()


def _usage_via_trace_span(client, usage):
    client.trace(name="trace").span(name="llm-call", usage=usage)


def _usage_via_span_span(client, usage):
    client.span(name="parent").span(name="llm-call", usage=usage)


def _usage_via_span_update(client, usage):
    client.span(name="llm-call").update(usage=usage)


def _usage_via_span_end(client, usage):
    client.span(name="llm-call").end(usage=usage)


def _usage_via_client_update_span(client, usage):
    span = client.span(name="llm-call")
    client.update_span(
        id=span.id,
        trace_id=span.trace_id,
        parent_span_id=None,
        project_name="Default Project",
        usage=usage,
    )


def _usage_via_update_current_span(client, usage):
    @opik.track(type="llm")
    def llm_call():
        opik_context.update_current_span(usage=usage)

    llm_call()


def _usage_via_start_as_current_span(client, usage):
    with opik.start_as_current_span(name="llm-call", type="llm") as span_data:
        span_data.update(usage=usage)


@pytest.mark.parametrize(
    "log_usage",
    [
        _usage_via_trace_span,
        _usage_via_span_span,
        _usage_via_span_update,
        _usage_via_span_end,
        _usage_via_client_update_span,
        _usage_via_update_current_span,
        _usage_via_start_as_current_span,
    ],
)
def test_user_passed_usage__float_value__warned(fake_backend, capture_log, log_usage):
    client = opik.Opik()

    log_usage(client, {"prompt_tokens": 3, "audio_seconds": 12.5})
    client.end()
    opik.flush_tracker()

    [record] = _float_usage_warnings(capture_log)
    assert "audio_seconds" in record.getMessage()


def test_update_current_span__float_kept_by_provider_set_earlier__not_warned(
    fake_backend, capture_log
):
    @opik.track(type="llm")
    def llm_call():
        opik_context.update_current_span(provider="openai")
        opik_context.update_current_span(
            usage={
                "prompt_tokens": 10,
                "completion_tokens": 5,
                "total_tokens": 15,
                "prompt_tokens_details": {"cached_tokens": 2.0},
            }
        )

    llm_call()
    opik.flush_tracker()

    assert _float_usage_warnings(capture_log) == []


# Parsed as OpenAI Responses usage, cache_read_input_tokens is an untyped extra and
# the float is dropped; Anthropic's usage model reads it as an int and keeps it.
USAGE_KEPT_ONLY_BY_ANTHROPIC = {
    "input_tokens": 10,
    "output_tokens": 5,
    "total_tokens": 15,
    "cache_read_input_tokens": 2.0,
}


def test_update_current_span__provider_set_after_usage_keeps_float__not_warned(
    fake_backend, capture_log
):
    @opik.track(type="llm")
    def llm_call():
        opik_context.update_current_span(usage=USAGE_KEPT_ONLY_BY_ANTHROPIC)
        opik_context.update_current_span(provider="anthropic")

    llm_call()
    opik.flush_tracker()

    logged_usage = fake_backend.trace_trees[0].spans[0].usage
    assert logged_usage["original_usage.cache_read_input_tokens"] == 2
    assert _float_usage_warnings(capture_log) == []


def test_update_current_span__provider_changed_after_usage_drops_float__warned(
    fake_backend, capture_log
):
    @opik.track(type="llm")
    def llm_call():
        opik_context.update_current_span(
            usage=USAGE_KEPT_ONLY_BY_ANTHROPIC, provider="anthropic"
        )
        opik_context.update_current_span(provider="openai")

    llm_call()
    opik.flush_tracker()

    logged_usage = fake_backend.trace_trees[0].spans[0].usage
    assert "original_usage.cache_read_input_tokens" not in logged_usage
    [record] = _float_usage_warnings(capture_log)
    assert "cache_read_input_tokens" in record.getMessage()


FORK_SCRIPT = textwrap.dedent(
    """
    import json
    import logging
    import os

    import opik
    from opik import logging_messages

    warnings = []

    class FloatUsageWarnings(logging.Handler):
        def emit(self, record):
            if record.msg == logging_messages.FLOAT_USAGE_VALUES_DROPPED:
                warnings.append(record)

    logging.getLogger("opik").addHandler(FloatUsageWarnings())

    parent_client = opik.Opik()
    parent_client.span(name="parent", usage={"audio_seconds": 12.5})
    parent_client.span(name="parent", usage={"audio_seconds": 12.5})
    parent_warnings = len(warnings)

    read_end, write_end = os.pipe()
    pid = os.fork()
    if pid == 0:
        os.close(read_end)
        del warnings[:]
        child_client = opik.Opik()
        child_client.span(name="child", usage={"audio_seconds": 12.5})
        os.write(write_end, str(len(warnings)).encode())
        os._exit(0)

    os.close(write_end)
    child_warnings = int(os.read(read_end, 16))
    os.waitpid(pid, 0)
    parent_client.end(timeout=1, flush=False)
    print(json.dumps({"parent": parent_warnings, "child": child_warnings}))
    """
)


@pytest.mark.skipif(not hasattr(os, "fork"), reason="os.fork is not available")
def test_fork__float_usage_warned_in_parent__warned_again_in_child():
    # The fork runs in a subprocess, so the pytest process never forks while its
    # own threads are running.
    env = dict(
        os.environ,
        OPIK_URL_OVERRIDE="http://127.0.0.1:9/api",
        OPIK_API_KEY="",
        OPIK_WORKSPACE="default",
        OPIK_CONFIG_PATH=os.devnull,
        OPIK_ANALYTICS_ENABLE="false",
        # With no proxy variable set, macOS looks proxies up through
        # CoreFoundation, which crashes a forked child.
        NO_PROXY="127.0.0.1",
    )
    completed = subprocess.run(
        [sys.executable, "-c", FORK_SCRIPT],
        capture_output=True,
        text=True,
        timeout=120,
        env=env,
    )

    assert completed.returncode == 0, completed.stderr
    result = json.loads(completed.stdout.strip().splitlines()[-1])
    assert result == {"parent": 1, "child": 1}
