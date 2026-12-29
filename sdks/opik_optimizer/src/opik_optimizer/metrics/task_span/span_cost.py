import dataclasses
import logging
import threading
from collections.abc import Callable
from decimal import Decimal
from typing import Any

import httpx
import litellm
import tenacity

import opik.exceptions
from opik.api_objects import opik_client
from opik.message_processing.emulation import models
from opik.evaluation.metrics import base_metric, score_result
from opik.rest_api.core.api_error import ApiError
from opik.rest_client_configurator.retry_decorator import RETRYABLE_STATUS_CODES

LOGGER = logging.getLogger(__name__)

RESOLVE_TIMEOUT_SECONDS = 5
RESOLVE_ATTEMPTS = 3
SPAN_REJECTED_STATUS_CODES = frozenset({400, 422})

# Opik 2.5.13 and older answer 503 with this message when model prices are turned off, which a
# retry can't change. From 2.5.14 a 503 from resolve only means the organization lookup failed.
PRICES_TURNED_OFF_MESSAGE = "Custom model prices are disabled"


@dataclasses.dataclass
class _CostAccumulator:
    """Internal class to accumulate cost data across span tree traversal."""

    total_cost: float = 0.0
    total_prompt_tokens: int = 0
    total_completion_tokens: int = 0
    processed_span_count: int = 0
    failed_span_count: int = 0


def _calculate_llm_call_cost(
    model: str, prompt_tokens: int, completion_tokens: int
) -> float | None:
    """
    Calculate cost for a single llm call using LiteLLM.

    Args:
        model: The model name used by the span.
        prompt_tokens: Number of input tokens.
        completion_tokens: Number of output tokens.

    Returns:
        Total cost in USD, or None if calculation fails.
    """
    try:
        prompt_cost, completion_cost = litellm.cost_per_token(
            model=model,
            prompt_tokens=prompt_tokens,
            completion_tokens=completion_tokens,
        )
        return (prompt_cost or 0.0) + (completion_cost or 0.0)
    except Exception as e:
        LOGGER.debug(
            "Failed to calculate cost for model %s: %s",
            model,
            str(e),
        )
        return None


def _opik_rest_client() -> Any:
    return opik_client.get_client_cached().rest_client


def _is_temporary(error: BaseException) -> bool:
    if isinstance(error, ApiError):
        prices_turned_off = (
            isinstance(error.body, dict)
            and error.body.get("message") == PRICES_TURNED_OFF_MESSAGE
        )
        return error.status_code in RETRYABLE_STATUS_CODES and not prices_turned_off
    return isinstance(
        error, (httpx.ConnectError, httpx.RemoteProtocolError, httpx.TimeoutException)
    )


# The SDK's REST retries don't cover model_prices, and adding it there would also retry the
# prices-turned-off 503 for every SDK caller, so the optimizer retries resolve itself.
@tenacity.retry(
    stop=tenacity.stop_after_attempt(RESOLVE_ATTEMPTS),
    wait=tenacity.wait_exponential(multiplier=3, min=5, max=15),
    retry=tenacity.retry_if_exception(_is_temporary),
    reraise=True,
)
def _resolve_with_retries(resolve: Callable[..., Any], **request: Any) -> Any:
    return resolve(**request)


# An ApiError's text carries the response headers and body, such as a proxy's error page.
def _describe(error: Exception) -> str:
    if isinstance(error, ApiError):
        return f"HTTP {error.status_code}"
    return type(error).__name__


# Opik prices a span from its full usage with the organization's model prices, so asking it gives
# the cost the span shows in Opik, cache reads and writes included, without a second calculator.
class _OpikPrices:
    def __init__(self, rest_client: Callable[[], Any]) -> None:
        self._rest_client = rest_client
        self._resolve: Callable[..., Any] | None = None
        self._available = True
        self._unpriced: set[tuple[str, str]] = set()
        self._costs: dict[
            tuple[str, str, tuple[tuple[str, int], ...]], float | None
        ] = {}
        self._lock = threading.Lock()

    # Once Opik can't answer, even after retries, pricing stays off for the run, so later spans
    # don't each wait through the retries again. Scoring threads share this instance, so the
    # lock keeps concurrent failures to a single warning.
    def _disable(self, reason: object) -> None:
        with self._lock:
            if not self._available:
                return
            self._available = False
        LOGGER.warning(
            "Opik couldn't price span costs (%s); using LiteLLM's public prices instead, "
            "which don't include your organization's model prices.",
            reason,
        )

    def _resolver(self) -> Callable[..., Any] | None:
        if self._resolve is None:
            try:
                rest_client = self._rest_client()
            except opik.exceptions.ConfigurationError as error:
                self._disable(error)
                return None
            resolve = getattr(
                getattr(rest_client, "model_prices", None), "resolve_model_price", None
            )
            if resolve is None:
                self._disable("this Opik SDK can't ask Opik for model prices")
                return None
            self._resolve = resolve
        return self._resolve

    def cost(
        self, model: str, provider: str | None, usage: dict[str, Any]
    ) -> float | None:
        pair = (model, provider or "")
        if not self._available or pair in self._unpriced:
            return None
        counts = tuple(
            sorted(
                (name, value)
                for name, value in usage.items()
                if isinstance(value, int) and not isinstance(value, bool)
            )
        )
        key = (*pair, counts)
        if key in self._costs:
            return self._costs[key]
        resolve = self._resolver()
        if resolve is None:
            return None
        try:
            resolution = _resolve_with_retries(
                resolve,
                model=model,
                provider=provider,
                usage=dict(counts),
                request_options={"timeout_in_seconds": RESOLVE_TIMEOUT_SECONDS},
            )
        except ApiError as error:
            if error.status_code in SPAN_REJECTED_STATUS_CODES:
                LOGGER.debug(
                    "Opik couldn't price a %s span (%s); using LiteLLM's price for it.",
                    model,
                    _describe(error),
                )
                self._costs[key] = None
                return None
            self._disable(_describe(error))
            return None
        except httpx.HTTPError as error:
            self._disable(_describe(error))
            return None
        if resolution.cost_source == "none":
            self._unpriced.add(pair)
            return None
        self._costs[key] = float(Decimal(resolution.cost))
        return self._costs[key]


def _process_span(
    span: models.SpanModel, accumulator: _CostAccumulator, opik_prices: _OpikPrices
) -> None:
    """
    Process a single span and update the cost accumulator.

    If the span already has a total_cost (e.g., from LLM integrations), use that.
    Otherwise, ask Opik what the span costs, and fall back to LiteLLM's public prices when
    Opik can't price it.

    Args:
        span: The span to process.
        accumulator: The accumulator to update with cost data.
        opik_prices: Opik's pricing for the span's model and usage.
    """
    # Check if span already has a cost calculated (e.g., from integration tracking)
    if span.total_cost is not None and span.total_cost > 0:
        accumulator.total_cost += span.total_cost
        accumulator.processed_span_count += 1

        # Still track token counts if available
        if span.usage is not None:
            accumulator.total_prompt_tokens += span.usage.get("prompt_tokens", 0)
            accumulator.total_completion_tokens += span.usage.get(
                "completion_tokens", 0
            )

        return

    # Otherwise, calculate cost from usage data
    if span.usage is None or span.model is None:
        return

    prompt_tokens = span.usage.get("prompt_tokens", 0)
    completion_tokens = span.usage.get("completion_tokens", 0)

    if prompt_tokens == 0 and completion_tokens == 0:
        return

    span_cost = opik_prices.cost(span.model, span.provider, span.usage)
    if span_cost is None:
        span_cost = _calculate_llm_call_cost(
            span.model, prompt_tokens, completion_tokens
        )

    if span_cost is not None:
        accumulator.total_cost += span_cost
        accumulator.total_prompt_tokens += prompt_tokens
        accumulator.total_completion_tokens += completion_tokens
        accumulator.processed_span_count += 1
    else:
        accumulator.failed_span_count += 1


def _traverse_span_tree(
    span: models.SpanModel, accumulator: _CostAccumulator, opik_prices: _OpikPrices
) -> None:
    """
    Recursively traverse the span tree and collect cost data.

    Args:
        span: The current span to process.
        accumulator: The accumulator to update with cost data.
        opik_prices: Opik's pricing for the span's model and usage.
    """
    _process_span(span, accumulator, opik_prices)

    if span.spans:
        for nested_span in span.spans:
            _traverse_span_tree(nested_span, accumulator, opik_prices)


def _build_result_metadata(accumulator: _CostAccumulator) -> dict:
    """
    Build metadata dict from the accumulated data.

    Args:
        accumulator: The cost accumulator with collected data.

    Returns:
        A dict containing cost accumulator data.
    """
    return {
        "total_cost": accumulator.total_cost,
        "total_prompt_tokens": accumulator.total_prompt_tokens,
        "total_completion_tokens": accumulator.total_completion_tokens,
        "processed_span_count": accumulator.processed_span_count,
        "failed_span_count": accumulator.failed_span_count,
    }


class SpanCost(base_metric.BaseMetric):
    """
    A metric that calculates the total cost of a span tree based on token usage.

    This metric recursively traverses the span tree and calculates costs. For spans
    that already have a `total_cost` field (e.g., from LLM integration tracking),
    it uses that value. Otherwise, it asks Opik what the span costs, which uses the
    organization's model prices set in Opik's Cost center over the built-in ones, and
    falls back to LiteLLM's public prices when Opik can't price it.

    Args:
        name: The name of the metric. Defaults to "span_cost".
        target: Optional target cost (USD) used to normalize output into
            a score in (0, 1], where higher is better. This is the recommended mode
            for `MultiMetricObjective`, where cost should be on a bounded scale.
            When None, returns raw USD cost.
        invert: Controls optimization direction when `target` is provided.
            - True (default): lower cost -> higher score.
            - False: higher cost -> higher score.
        target_cost_usd: Backward-compatible alias for `target`.
        track: Whether to track the metric. Defaults to True.
        project_name: Optional project name to track the metric in for the cases when
            there is no parent span/trace to inherit project name from.
        opik_rest_client: Optional function returning the Opik REST client used to ask
            Opik what a span costs. Defaults to the global Opik client's.

    Example:
        >>> from opik.evaluation.metrics.task_span import SpanCost
        >>> cost_metric = SpanCost(target=1.0)
        >>> result = cost_metric.score(task_span)
        >>> print(result.value)  # Total cost calculated from usage across span tree
        >>> print(result.reason)  # Detailed breakdown (set when target is provided)

    Note:
        - Prioritizes existing `total_cost` from spans over calculated costs
        - Prices spans without `total_cost` the way Opik prices them, including your
          organization's model prices and cached tokens
        - Retries Opik on temporary errors, and uses LiteLLM's public prices for the rest
          of the run when Opik can't answer (an older Opik, model prices turned off, no
          connection after the retries)
        - Uses LiteLLM's price for a model Opik has no price for, or a span Opik rejects
        - Spans without usage data or without a recognized model will be skipped
        - Returns a soft-failed score when `task_span` is missing
    """

    def __init__(
        self,
        name: str = "span_cost",
        track: bool = True,
        project_name: str | None = None,
        *,
        target: float | None = None,
        invert: bool = True,
        target_cost_usd: float | None = None,
        opik_rest_client: Callable[[], Any] | None = None,
    ):
        super().__init__(name=name, track=track, project_name=project_name)
        if target is not None and target_cost_usd is not None:
            raise ValueError(
                "Received both `target` and `target_cost_usd`; use only `target`."
            )
        resolved_target = target if target is not None else target_cost_usd
        if resolved_target is not None and float(resolved_target) <= 0:
            raise ValueError("SpanCost `target` must be > 0 when provided.")

        self.target_cost_usd = (
            None if resolved_target is None else float(resolved_target)
        )
        self.invert = bool(invert)
        self._opik_prices = _OpikPrices(opik_rest_client or _opik_rest_client)

    def score(
        self, task_span: models.SpanModel | None = None, **_: Any
    ) -> score_result.ScoreResult:
        """
        Calculate the total cost based on the span's token usage, recursively traversing the span tree.

        Args:
            task_span: The span model containing usage information and nested spans.
            **_: Additional keyword arguments that are ignored.

        Returns:
            score_result.ScoreResult: A ScoreResult object with the calculated cost value.

        Raises:
            MetricComputationError: If all spans with usage data failed cost calculation,
                indicating a critical error in the metric computation.
        """
        if task_span is None:
            return score_result.ScoreResult(
                name=self.name,
                value=0.0,
                reason=(
                    "SpanCost could not compute because `task_span` was not provided "
                    "by the evaluation runtime."
                ),
                scoring_failed=True,
            )

        accumulator = _CostAccumulator()
        _traverse_span_tree(task_span, accumulator, self._opik_prices)

        # Critical error: spans with usage data exist but all failed cost calculation
        if accumulator.failed_span_count > 0 and accumulator.processed_span_count == 0:
            raise opik.exceptions.MetricComputationError(
                f"Failed to calculate cost for all {accumulator.failed_span_count} span(s) "
                f"with usage data. Check that model names are priced in Opik or "
                f"recognized by LiteLLM "
                f"and that the litellm package is properly installed. "
                f"(metric={self.name})"
            )

        if self.target_cost_usd is None:
            return score_result.ScoreResult(
                value=accumulator.total_cost,
                name=self.name,
                metadata=_build_result_metadata(accumulator),
            )

        raw_cost = float(accumulator.total_cost)
        normalized = raw_cost / self.target_cost_usd
        if self.invert:
            value = 1.0 / (1.0 + normalized)
        else:
            value = normalized / (1.0 + normalized)

        direction = "lower-is-better" if self.invert else "higher-is-better"
        return score_result.ScoreResult(
            name=self.name,
            value=value,
            reason=(
                f"Total span cost={raw_cost:.6f} USD -> score={value:.3f} "
                f"(target={self.target_cost_usd:.6f}, direction={direction})"
            ),
            metadata={
                "_raw_span_cost_usd": raw_cost,
                "_target_cost_usd": self.target_cost_usd,
                "_invert": self.invert,
            },
        )
