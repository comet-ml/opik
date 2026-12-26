import asyncio
from typing import Optional
from unittest import mock

import anthropic
import httpx2 as httpx
import pytest

import opik
from opik.integrations.anthropic import stream_patchers, track_anthropic

MODEL = "claude-sonnet-4-5"
MESSAGES = [{"role": "user", "content": "hi"}]
RATE_LIMIT = {
    "type": "error",
    "error": {"type": "rate_limit_error", "message": "slow down"},
}


def _rate_limit_response(request: httpx.Request) -> httpx.Response:
    return httpx.Response(429, json=RATE_LIMIT)


def _connect_error(request: httpx.Request) -> httpx.Response:
    raise httpx.ConnectError("connection refused", request=request)


def _sync_client(
    handler=_rate_limit_response,
    *,
    tracked: bool = True,
    project_name: Optional[str] = None,
):
    client = anthropic.Anthropic(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.Client(transport=httpx.MockTransport(handler)),
    )
    if tracked:
        return track_anthropic(client, project_name=project_name)
    return client


def _async_client(
    handler=_rate_limit_response,
    *,
    tracked: bool = True,
    project_name: Optional[str] = None,
):
    client = anthropic.AsyncAnthropic(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
    )
    if tracked:
        return track_anthropic(client, project_name=project_name)
    return client


def test_messages_stream__rate_limit__ends_span_and_trace_with_error(fake_backend):
    client = _sync_client()

    with pytest.raises(anthropic.RateLimitError):
        with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RateLimitError"

    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.model == MODEL
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RateLimitError"
    assert "slow down" in span.error_info["message"]


def test_messages_stream__connection_error__ends_span_and_trace_with_error(
    fake_backend,
):
    client = _sync_client(handler=_connect_error)

    with pytest.raises(anthropic.APIConnectionError):
        with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "APIConnectionError"

    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "APIConnectionError"


def test_beta_messages_stream__rate_limit__ends_span_and_trace_with_error(
    fake_backend,
):
    client = _sync_client()

    with pytest.raises(anthropic.RateLimitError):
        with client.beta.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RateLimitError"

    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RateLimitError"


@pytest.mark.asyncio
async def test_async_messages_stream__rate_limit__ends_span_and_trace_with_error(
    fake_backend,
):
    client = _async_client()

    with pytest.raises(anthropic.RateLimitError):
        async with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            await stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RateLimitError"

    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.model == MODEL
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RateLimitError"


@pytest.mark.asyncio
async def test_async_beta_messages_stream__rate_limit__ends_span_and_trace_with_error(
    fake_backend,
):
    client = _async_client()

    with pytest.raises(anthropic.RateLimitError):
        async with client.beta.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            await stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "RateLimitError"

    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RateLimitError"


def test_messages_stream__rate_limit_inside_tracked_function__ends_child_span(
    fake_backend,
):
    client = _sync_client()

    @opik.track
    def run_agent():
        with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            stream.get_final_message()

    with pytest.raises(anthropic.RateLimitError):
        run_agent()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None

    parent_span = trace_tree.spans[0]
    assert parent_span.end_time is not None
    assert len(parent_span.spans) == 1

    anthropic_span = parent_span.spans[0]
    assert anthropic_span.end_time is not None
    assert anthropic_span.error_info is not None
    assert anthropic_span.error_info["exception_type"] == "RateLimitError"


@pytest.mark.asyncio
async def test_async_messages_stream__rate_limit_inside_tracked_function__ends_child_span(
    fake_backend,
):
    client = _async_client()

    @opik.track
    async def run_agent():
        async with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            await stream.get_final_message()

    with pytest.raises(anthropic.RateLimitError):
        await run_agent()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None

    parent_span = trace_tree.spans[0]
    assert parent_span.end_time is not None
    assert len(parent_span.spans) == 1

    anthropic_span = parent_span.spans[0]
    assert anthropic_span.end_time is not None
    assert anthropic_span.error_info is not None
    assert anthropic_span.error_info["exception_type"] == "RateLimitError"


def test_messages_stream__rate_limit_with_start_logging_disabled__still_logs_error(
    fake_backend, monkeypatch
):
    monkeypatch.setenv("OPIK_LOG_START_TRACE_SPAN", "false")
    client = _sync_client()

    with pytest.raises(anthropic.RateLimitError):
        with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RateLimitError"


def test_messages_stream__untracked_client_rate_limit__propagates_without_logging(
    fake_backend,
):
    # Ensure class-level patch is installed first via a tracked client.
    tracked = _sync_client(tracked=True)
    with pytest.raises(anthropic.RateLimitError):
        with tracked.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES):
            pass
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1

    untracked = _sync_client(tracked=False)
    with pytest.raises(anthropic.RateLimitError):
        with untracked.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES):
            pass
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1


@pytest.mark.asyncio
async def test_async_messages_stream__untracked_client_rate_limit__propagates_without_logging(
    fake_backend,
):
    tracked = _async_client(tracked=True)
    with pytest.raises(anthropic.RateLimitError):
        async with tracked.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ):
            pass
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1

    untracked = _async_client(tracked=False)
    with pytest.raises(anthropic.RateLimitError):
        async with untracked.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ):
            pass
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1


def test_messages_stream__interleaved_clients_preserve_own_project_and_error(
    fake_backend,
):
    client_a = _sync_client(project_name="project-a")
    client_b = _sync_client(project_name="project-b")

    manager_a = client_a.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES)
    manager_b = client_b.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES)

    with pytest.raises(anthropic.RateLimitError):
        with manager_a:
            pass
    with pytest.raises(anthropic.RateLimitError):
        with manager_b:
            pass
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 2
    projects = {t.project_name for t in fake_backend.trace_trees}
    assert projects == {"project-a", "project-b"}
    for t in fake_backend.trace_trees:
        assert t.end_time is not None
        assert t.spans[0].end_time is not None
        assert t.spans[0].error_info["exception_type"] == "RateLimitError"


@pytest.mark.asyncio
async def test_async_messages_stream__cancelled_during_aenter__ends_span_and_trace(
    fake_backend,
):
    entered = asyncio.Event()

    async def _blocking_handler(request: httpx.Request) -> httpx.Response:
        entered.set()
        await asyncio.sleep(60)
        return _rate_limit_response(request)

    client = _async_client(handler=_blocking_handler)

    async def _run():
        async with client.messages.stream(
            model=MODEL, max_tokens=5, messages=MESSAGES
        ) as stream:
            await stream.get_final_message()

    task = asyncio.create_task(_run())
    await entered.wait()
    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == "CancelledError"

    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "CancelledError"


def test_messages_stream__reentering_failed_manager_does_not_double_finish():
    manager = _sync_client(tracked=False).messages.stream(
        model=MODEL, max_tokens=5, messages=MESSAGES
    )
    callback = mock.Mock()
    stream_patchers.patch_sync_message_stream_manager(
        manager,
        span_to_end=mock.Mock(),
        trace_to_end=mock.Mock(),
        finally_callback=callback,
    )

    with pytest.raises(anthropic.RateLimitError):
        manager.__enter__()
    with pytest.raises(anthropic.RateLimitError):
        manager.__enter__()

    callback.assert_called_once()
    assert callback.call_args.kwargs["output"] is None
    assert callback.call_args.kwargs["error_info"]["exception_type"] == "RateLimitError"
