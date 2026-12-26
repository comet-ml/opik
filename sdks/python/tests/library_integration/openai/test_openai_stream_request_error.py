"""`beta.chat.completions.stream()` sends its request when the manager is entered.

If that request fails there is no stream to iterate, so the span has to be ended
by the patched `__enter__` / `__aenter__`. These tests run offline.
"""

import asyncio
from typing import Any, Callable, Type
from unittest import mock

import httpx2 as httpx
import openai
import pytest

import opik
from opik.integrations.openai import track_openai

from ...testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal
from .constants import MODEL_FOR_TESTS


MESSAGES = [{"role": "user", "content": "hi"}]


def _rate_limit(request: Any) -> Any:
    return httpx.Response(
        429, json={"error": {"message": "slow down", "type": "rate_limit_error"}}
    )


def _connection_error(request: Any) -> Any:
    raise httpx.ConnectError("connection refused", request=request)


def _sync_client(handler: Callable[[Any], Any]) -> openai.OpenAI:
    return openai.OpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.Client(transport=httpx.MockTransport(handler)),
    )


def _async_client(handler: Callable[[Any], Any]) -> openai.AsyncOpenAI:
    return openai.AsyncOpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)),
    )


def _enter_sync(client: openai.OpenAI) -> None:
    with client.beta.chat.completions.stream(
        model=MODEL_FOR_TESTS, messages=MESSAGES
    ) as stream:
        for _ in stream:
            pass


async def _enter_async(client: openai.AsyncOpenAI) -> None:
    async with client.beta.chat.completions.stream(
        model=MODEL_FOR_TESTS, messages=MESSAGES
    ) as stream:
        async for _ in stream:
            pass


def _failed_span(exception_type: str) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        type="llm",
        name="chat_completion_stream",
        input={"messages": MESSAGES},
        output=None,
        tags=["openai"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        error_info={
            "exception_type": exception_type,
            # A cancellation has no message.
            "message": mock.ANY,
            "traceback": ANY_BUT_NONE,
        },
        model=MODEL_FOR_TESTS,
        provider="openai",
        spans=[],
        source="sdk",
    )


def _assert_failed_call_logged(fake_backend: Any, exception_type: str) -> None:
    opik.flush_tracker()

    expected_span = _failed_span(exception_type)
    expected_trace = TraceModel(
        id=ANY_BUT_NONE,
        name="chat_completion_stream",
        input={"messages": MESSAGES},
        output=None,
        tags=["openai"],
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info=expected_span.error_info,
        spans=[expected_span],
        source="sdk",
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected_trace, fake_backend.trace_trees[0])


REQUEST_FAILURES = pytest.mark.parametrize(
    ("handler", "expected_exception"),
    [
        (_rate_limit, openai.RateLimitError),
        (_connection_error, openai.APIConnectionError),
    ],
    ids=["rate_limit", "connection_error"],
)


@REQUEST_FAILURES
def test_beta_stream__request_fails__span_and_trace_ended_with_error(
    fake_backend: Any, handler: Callable, expected_exception: Type[Exception]
) -> None:
    client = track_openai(_sync_client(handler))

    with pytest.raises(expected_exception):
        _enter_sync(client)

    _assert_failed_call_logged(fake_backend, expected_exception.__name__)


@REQUEST_FAILURES
def test_async_beta_stream__request_fails__span_and_trace_ended_with_error(
    fake_backend: Any, handler: Callable, expected_exception: Type[Exception]
) -> None:
    client = track_openai(_async_client(handler))

    with pytest.raises(expected_exception):
        asyncio.run(_enter_async(client))

    _assert_failed_call_logged(fake_backend, expected_exception.__name__)


def test_async_beta_stream__cancelled_while_request_is_sent__span_and_trace_ended(
    fake_backend: Any,
) -> None:
    async def cancel_during_request() -> None:
        request_sent = asyncio.Event()

        async def never_answers(request: Any) -> Any:
            request_sent.set()
            await asyncio.Event().wait()

        client = track_openai(_async_client(never_answers))
        task = asyncio.create_task(_enter_async(client))
        await asyncio.wait_for(request_sent.wait(), timeout=10)
        task.cancel()
        await task

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(cancel_during_request())

    _assert_failed_call_logged(fake_backend, "CancelledError")


def test_beta_stream__request_fails_inside_tracked_function__child_span_ended(
    fake_backend: Any,
) -> None:
    client = track_openai(_sync_client(_rate_limit))

    @opik.track
    def agent() -> None:
        _enter_sync(client)

    with pytest.raises(openai.RateLimitError):
        agent()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    agent_span = fake_backend.trace_trees[0].spans[0]
    assert agent_span.end_time is not None
    assert len(agent_span.spans) == 1
    assert_equal(_failed_span("RateLimitError"), agent_span.spans[0])


def test_beta_stream__untracked_client_request_fails__nothing_logged(
    fake_backend: Any,
) -> None:
    with pytest.raises(openai.RateLimitError):
        _enter_sync(track_openai(_sync_client(_rate_limit)))
    with pytest.raises(openai.RateLimitError):
        _enter_sync(_sync_client(_rate_limit))
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
