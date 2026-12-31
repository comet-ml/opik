import asyncio
from typing import Any, Callable, Optional
from unittest import mock

import anthropic
import httpx2 as httpx
import pytest

import opik
from opik.integrations.anthropic import messages_create_decorator, track_anthropic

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
    handler: Callable[[httpx.Request], httpx.Response] = _rate_limit_response,
    *,
    tracked: bool = True,
    project_name: Optional[str] = None,
) -> anthropic.Anthropic:
    client = anthropic.Anthropic(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.Client(transport=httpx.MockTransport(handler)),
    )
    if tracked:
        return track_anthropic(client, project_name=project_name)
    return client


def _async_client(
    handler: Callable[[httpx.Request], Any] = _rate_limit_response,
    *,
    tracked: bool = True,
    project_name: Optional[str] = None,
) -> anthropic.AsyncAnthropic:
    client = anthropic.AsyncAnthropic(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
    )
    if tracked:
        return track_anthropic(client, project_name=project_name)
    return client


def _messages_stream(client: Any) -> Any:
    return client.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES)


def _beta_messages_stream(client: Any) -> Any:
    return client.beta.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES)


@pytest.mark.parametrize(
    ("open_stream", "handler", "expected_exc", "expected_exc_name"),
    [
        (
            _messages_stream,
            _rate_limit_response,
            anthropic.RateLimitError,
            "RateLimitError",
        ),
        (
            _messages_stream,
            _connect_error,
            anthropic.APIConnectionError,
            "APIConnectionError",
        ),
        (
            _beta_messages_stream,
            _rate_limit_response,
            anthropic.RateLimitError,
            "RateLimitError",
        ),
    ],
    ids=[
        "messages.stream-429",
        "messages.stream-connect-error",
        "beta.messages.stream-429",
    ],
)
def test_sync_stream_enter_error__ends_span_and_trace(
    fake_backend,
    open_stream,
    handler,
    expected_exc,
    expected_exc_name,
):
    client = _sync_client(handler=handler)

    with pytest.raises(expected_exc):
        with open_stream(client) as stream:
            stream.get_final_message()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert trace_tree.error_info is not None
    assert trace_tree.error_info["exception_type"] == expected_exc_name

    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.model == MODEL
    assert span.error_info is not None
    assert span.error_info["exception_type"] == expected_exc_name


@pytest.mark.parametrize(
    "open_stream",
    [_messages_stream, _beta_messages_stream],
    ids=["messages.stream-429", "beta.messages.stream-429"],
)
@pytest.mark.asyncio
async def test_async_stream_enter_error__ends_span_and_trace(fake_backend, open_stream):
    client = _async_client()

    with pytest.raises(anthropic.RateLimitError):
        async with open_stream(client) as stream:
            await stream.get_final_message()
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


def test_messages_stream__reentering_failed_manager_does_not_double_finish(
    fake_backend,
):
    client = _sync_client()

    with mock.patch.object(
        messages_create_decorator.AnthropicMessagesCreateDecorator,
        "_after_call",
        autospec=True,
        wraps=messages_create_decorator.AnthropicMessagesCreateDecorator._after_call,
    ) as after_call_spy:
        manager = client.messages.stream(model=MODEL, max_tokens=5, messages=MESSAGES)
        with pytest.raises(anthropic.RateLimitError):
            with manager:
                pass
        with pytest.raises(anthropic.RateLimitError):
            with manager:
                pass

    opik.flush_tracker()
    after_call_spy.assert_called_once()
    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].spans[0].end_time is not None


def test_messages_stream__tracking_callback_error_does_not_mask_api_error(
    fake_backend,
):
    client = _sync_client()

    with mock.patch.object(
        messages_create_decorator.AnthropicMessagesCreateDecorator,
        "_after_call",
        side_effect=RuntimeError("observability backend failure"),
    ):
        with pytest.raises(anthropic.RateLimitError):
            with client.messages.stream(
                model=MODEL, max_tokens=5, messages=MESSAGES
            ) as stream:
                stream.get_final_message()
