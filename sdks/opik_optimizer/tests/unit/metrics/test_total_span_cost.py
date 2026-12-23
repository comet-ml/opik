import logging
import threading
from collections.abc import Callable, Iterator
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import MagicMock, patch
from typing import Any

import httpx
import pytest
import opik.exceptions
from opik.message_processing.emulation.models import SpanModel
from opik.rest_api.core.api_error import ApiError
from opik_optimizer.metrics import SpanCost
from opik_optimizer.metrics.task_span import span_cost


NOW = datetime(2020, 1, 1)


def make_span(
    *,
    span_id: str = "span-test",
    name: str = "test_span",
    model: str | None = None,
    provider: str | None = None,
    usage: dict[str, int] | None = None,
    total_cost: float | None = None,
    spans: list[SpanModel] | None = None,
) -> SpanModel:
    """Create a SpanModel with consistent defaults for tests."""
    return SpanModel(
        id=span_id,
        type="llm",
        name=name,
        project_name="test-project",
        start_time=NOW,
        end_time=NOW,
        model=model,
        provider=provider,
        usage=usage,
        total_cost=total_cost,
        spans=spans or [],
        source="optimization",
    )


def assert_cost_result(
    *,
    result: Any,
    expected_cost: float,
    processed_span_count: int,
    total_prompt_tokens: int = 0,
    total_completion_tokens: int = 0,
    failed_span_count: int = 0,
    metric_name: str = "span_cost",
) -> None:
    assert result.name == metric_name
    assert result.value == pytest.approx(expected_cost)
    assert result.metadata["processed_span_count"] == processed_span_count
    assert result.metadata["failed_span_count"] == failed_span_count
    assert result.metadata["total_prompt_tokens"] == total_prompt_tokens
    assert result.metadata["total_completion_tokens"] == total_completion_tokens


class TestSpanCost:
    def test_calculates_cost_from_usage__happyflow(self) -> None:
        """Test that cost is calculated correctly from token usage"""
        rest_client, _ = fake_opik(cost_source="none")
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="gpt-3.5-turbo",
            usage={"prompt_tokens": 100, "completion_tokens": 50},
            total_cost=None,
        )

        # Mock LiteLLM cost calculation
        with patch("litellm.cost_per_token") as mock_cost:
            # litellm.cost_per_token returns (total_prompt_cost, total_completion_cost)
            mock_cost.return_value = (0.01, 0.01)

            result = metric.score(task_span=span)

        assert_cost_result(
            result=result,
            expected_cost=0.02,
            processed_span_count=1,
            total_prompt_tokens=100,
            total_completion_tokens=50,
        )

    def test_traverses_nested_spans__accumulates_costs(self) -> None:
        """Test that nested spans are traversed and costs are accumulated"""
        metric = SpanCost()

        root_span = make_span(
            span_id="span-root",
            name="root",
            total_cost=0.03,
            spans=[
                make_span(span_id="span-nested1", name="nested1", total_cost=0.01),
                make_span(span_id="span-nested2", name="nested2", total_cost=0.02),
            ],
        )

        result = metric.score(task_span=root_span)

        assert_cost_result(result=result, expected_cost=0.06, processed_span_count=3)

    def test_raises_error_when_all_spans_fail_cost_calculation(self) -> None:
        """Test that MetricComputationError is raised when all spans fail cost calculation"""
        rest_client, _ = fake_opik(cost_source="none")
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="unknown-model",
            usage={"prompt_tokens": 100, "completion_tokens": 50},
        )

        # Mock LiteLLM to fail cost calculation
        with patch("litellm.cost_per_token") as mock_cost:
            mock_cost.side_effect = Exception("Unknown model")

            # Act & Assert
            with pytest.raises(opik.exceptions.MetricComputationError) as exc_info:
                metric.score(task_span=span)

            assert "Failed to calculate cost for all 1 span(s)" in str(exc_info.value)

    def test_handles_mixed_success_and_failure__returns_partial_results(self) -> None:
        """Test that partial results are returned when some spans fail cost calculation"""
        rest_client, _ = fake_opik(cost_source="none")
        metric = SpanCost(opik_rest_client=rest_client)

        root_span = make_span(
            span_id="span-root",
            name="root",
            spans=[
                make_span(span_id="span-success", name="success", total_cost=0.05),
                make_span(
                    span_id="span-failing",
                    name="failing",
                    model="unknown-model",
                    usage={"prompt_tokens": 100, "completion_tokens": 50},
                ),
            ],
        )

        # Mock LiteLLM to fail for unknown model
        with patch("litellm.cost_per_token") as mock_cost:
            mock_cost.side_effect = Exception("Unknown model")

            result = metric.score(task_span=root_span)

        assert_cost_result(
            result=result,
            expected_cost=0.05,
            processed_span_count=1,
            failed_span_count=1,
        )


def fake_opik(
    *, cost: str = "0", cost_source: str = "organization"
) -> tuple[Callable[[], Any], MagicMock]:
    rest_client = MagicMock()
    rest_client.model_prices.resolve_model_price.return_value = SimpleNamespace(
        cost=cost, cost_source=cost_source
    )
    return (lambda: rest_client), rest_client.model_prices.resolve_model_price


# Patching time.sleep instead would also stub the sleeps of opik's and litellm's background
# threads, which then spin.
@pytest.fixture
def retry_waits() -> Iterator[MagicMock]:
    with patch.object(span_cost._resolve_with_retries.retry, "sleep") as sleep:
        yield sleep


# opik logs one-time warnings of its own (such as "No project name configured") in whichever
# test happens to run first, so count only span_cost's.
def pricing_warnings(caplog: pytest.LogCaptureFixture) -> list[logging.LogRecord]:
    return [
        record
        for record in caplog.records
        if record.name == span_cost.LOGGER.name and record.levelno == logging.WARNING
    ]


class TestSpanCostWithOpikPrices:
    def test_span_cost__opik_prices_the_span__uses_opik_cost_not_litellm(
        self,
    ) -> None:
        rest_client, resolve = fake_opik(cost="0.0125")
        usage = {
            "prompt_tokens": 1000,
            "completion_tokens": 100,
            "prompt_tokens_details.cached_tokens": 400,
        }
        span = make_span(model="acme-chat", provider="acme", usage=usage)

        with patch("litellm.cost_per_token") as litellm_cost:
            result = SpanCost(opik_rest_client=rest_client).score(task_span=span)

        litellm_cost.assert_not_called()
        resolve.assert_called_once_with(
            model="acme-chat",
            provider="acme",
            usage=usage,
            request_options={"timeout_in_seconds": span_cost.RESOLVE_TIMEOUT_SECONDS},
        )
        assert_cost_result(
            result=result,
            expected_cost=0.0125,
            processed_span_count=1,
            total_prompt_tokens=1000,
            total_completion_tokens=100,
        )

    def test_span_cost__free_organization_price__costs_zero_not_missing(
        self,
    ) -> None:
        rest_client, _ = fake_opik(cost="0")
        span = make_span(model="our-free-model", usage={"prompt_tokens": 10})

        with patch("litellm.cost_per_token") as litellm_cost:
            result = SpanCost(opik_rest_client=rest_client).score(task_span=span)

        litellm_cost.assert_not_called()
        assert_cost_result(
            result=result,
            expected_cost=0.0,
            processed_span_count=1,
            total_prompt_tokens=10,
        )

    @pytest.mark.parametrize(
        "error",
        [
            ApiError(status_code=404, body="no model prices API"),
            ApiError(
                status_code=503,
                body={"code": 503, "message": span_cost.PRICES_TURNED_OFF_MESSAGE},
            ),
            ApiError(status_code=401, body="wrong API key"),
        ],
    )
    def test_span_cost__opik_cannot_answer__falls_back_to_litellm_for_the_run_without_retrying(
        self,
        error: Exception,
        caplog: pytest.LogCaptureFixture,
        retry_waits: MagicMock,
    ) -> None:
        rest_client, resolve = fake_opik()
        resolve.side_effect = error
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            first = metric.score(task_span=span)
            second = metric.score(task_span=span)

        assert resolve.call_count == 1
        retry_waits.assert_not_called()
        assert first.value == pytest.approx(0.03)
        assert second.value == pytest.approx(0.03)
        assert len(pricing_warnings(caplog)) == 1

    @pytest.mark.parametrize(
        "error",
        [
            ApiError(
                status_code=503,
                body={"code": 503, "message": "Organization lookup failed"},
            ),
            ApiError(status_code=429, body="too many requests"),
            ApiError(status_code=502, body="<html>bad gateway</html>"),
            httpx.ConnectError("connection refused"),
            httpx.RemoteProtocolError("server disconnected"),
            httpx.ReadTimeout("timed out"),
        ],
    )
    def test_span_cost__temporary_failure__retries_and_keeps_opik_prices(
        self,
        error: Exception,
        caplog: pytest.LogCaptureFixture,
        retry_waits: MagicMock,
    ) -> None:
        rest_client, resolve = fake_opik(cost="0.5")
        resolve.side_effect = [error, resolve.return_value]
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token") as litellm_cost:
            result = metric.score(task_span=span)

        litellm_cost.assert_not_called()
        assert resolve.call_count == 2
        assert retry_waits.call_count == 1
        assert result.value == pytest.approx(0.5)
        assert pricing_warnings(caplog) == []

    def test_span_cost__opik_fails_every_retry__falls_back_to_litellm_for_the_run(
        self, caplog: pytest.LogCaptureFixture, retry_waits: MagicMock
    ) -> None:
        rest_client, resolve = fake_opik()
        resolve.side_effect = httpx.ConnectError("connection refused")
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            first = metric.score(task_span=span)
            second = metric.score(task_span=span)

        assert resolve.call_count == span_cost.RESOLVE_ATTEMPTS
        assert retry_waits.call_count == span_cost.RESOLVE_ATTEMPTS - 1
        assert first.value == pytest.approx(0.03)
        assert second.value == pytest.approx(0.03)
        assert len(pricing_warnings(caplog)) == 1

    @pytest.mark.parametrize("status_code", [400, 422])
    def test_span_cost__opik_rejects_one_span__falls_back_for_that_span_only(
        self,
        status_code: int,
        caplog: pytest.LogCaptureFixture,
        retry_waits: MagicMock,
    ) -> None:
        rest_client, resolve = fake_opik(cost="0.5")
        resolve.side_effect = [
            ApiError(status_code=status_code, body="invalid usage"),
            resolve.return_value,
        ]
        metric = SpanCost(opik_rest_client=rest_client)
        odd_span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )
        other_span = make_span(model="gpt-4o", usage={"prompt_tokens": 7})

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            odd = metric.score(task_span=odd_span)
            other = metric.score(task_span=other_span)
            odd_again = metric.score(task_span=odd_span)

        assert odd.value == pytest.approx(0.03)
        assert other.value == pytest.approx(0.5)
        assert odd_again.value == pytest.approx(0.03)
        assert resolve.call_count == 2
        retry_waits.assert_not_called()
        assert pricing_warnings(caplog) == []

    @pytest.mark.parametrize(
        "error, reason",
        [
            (
                ApiError(
                    status_code=404,
                    headers={"set-cookie": "session=secret"},
                    body="<html>proxy error page</html>",
                ),
                "HTTP 404",
            ),
            (httpx.ConnectError("connection refused"), "ConnectError"),
        ],
    )
    def test_span_cost__opik_cannot_answer__warning_names_the_error_not_the_response(
        self,
        error: Exception,
        reason: str,
        caplog: pytest.LogCaptureFixture,
        retry_waits: MagicMock,
    ) -> None:
        rest_client, resolve = fake_opik()
        resolve.side_effect = error
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            SpanCost(opik_rest_client=rest_client).score(task_span=span)

        [warning] = pricing_warnings(caplog)
        assert f"({reason})" in warning.getMessage()
        assert "secret" not in warning.getMessage()
        assert "<html>" not in warning.getMessage()

    def test_span_cost__concurrent_resolve_failures__logs_one_warning(
        self, caplog: pytest.LogCaptureFixture, retry_waits: MagicMock
    ) -> None:
        thread_count = 8
        all_threads_resolving = threading.Barrier(thread_count, timeout=5)

        def unreachable_opik(**_: Any) -> None:
            all_threads_resolving.wait()
            raise httpx.ConnectError("connection refused")

        rest_client, resolve = fake_opik()
        resolve.side_effect = unreachable_opik
        metric = SpanCost(opik_rest_client=rest_client)
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            with ThreadPoolExecutor(max_workers=thread_count) as pool:
                results = list(
                    pool.map(
                        lambda _: metric.score(task_span=span), range(thread_count)
                    )
                )

        assert [result.value for result in results] == pytest.approx(
            [0.03] * thread_count
        )
        assert len(pricing_warnings(caplog)) == 1

    def test_span_cost__sdk_without_model_prices__falls_back_to_litellm(
        self,
    ) -> None:
        metric = SpanCost(opik_rest_client=lambda: SimpleNamespace())
        span = make_span(
            model="gpt-4o", usage={"prompt_tokens": 100, "completion_tokens": 50}
        )

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            result = metric.score(task_span=span)

        assert result.value == pytest.approx(0.03)

    def test_span_cost__programming_error_in_the_opik_call__propagates(
        self,
    ) -> None:
        rest_client, resolve = fake_opik()
        resolve.side_effect = TypeError("unexpected keyword argument")
        span = make_span(model="gpt-4o", usage={"prompt_tokens": 100})

        with pytest.raises(TypeError):
            SpanCost(opik_rest_client=rest_client).score(task_span=span)

    def test_span_cost__model_opik_has_no_price_for__uses_litellm_and_asks_once(
        self,
    ) -> None:
        rest_client, resolve = fake_opik(cost_source="none")
        metric = SpanCost(opik_rest_client=rest_client)

        with patch("litellm.cost_per_token", return_value=(0.01, 0.02)):
            first = metric.score(
                task_span=make_span(model="new-model", usage={"prompt_tokens": 1})
            )
            second = metric.score(
                task_span=make_span(model="new-model", usage={"prompt_tokens": 2})
            )

        assert resolve.call_count == 1
        assert first.value == pytest.approx(0.03)
        assert second.value == pytest.approx(0.03)

    def test_span_cost__same_model_provider_and_usage__asks_opik_once(
        self,
    ) -> None:
        rest_client, resolve = fake_opik(cost="0.5")
        metric = SpanCost(opik_rest_client=rest_client)
        same = {"prompt_tokens": 100, "completion_tokens": 50}

        metric.score(
            task_span=make_span(model="acme-chat", provider="acme", usage=same)
        )
        metric.score(
            task_span=make_span(model="acme-chat", provider="acme", usage=dict(same))
        )
        metric.score(
            task_span=make_span(
                model="acme-chat", provider="acme", usage={"prompt_tokens": 7}
            )
        )

        assert resolve.call_count == 2

    def test_span_cost__client_set_cost__wins_over_opik(self) -> None:
        rest_client, resolve = fake_opik(cost="9")
        span = make_span(
            model="acme-chat", usage={"prompt_tokens": 100}, total_cost=0.25
        )

        result = SpanCost(opik_rest_client=rest_client).score(task_span=span)

        resolve.assert_not_called()
        assert result.value == pytest.approx(0.25)
