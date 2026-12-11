from unittest.mock import MagicMock

import httpx
import pytest

from opik_optimizer.metrics.task_span import span_cost


# A SpanCost built without opik_rest_client asks the global Opik client, which would reach a real
# backend from a unit test.
@pytest.fixture(autouse=True)
def opik_unreachable(monkeypatch: pytest.MonkeyPatch) -> None:
    rest_client = MagicMock()
    rest_client.model_prices.resolve_model_price.side_effect = httpx.ConnectError(
        "no Opik backend in unit tests"
    )
    monkeypatch.setattr(span_cost, "_opik_rest_client", lambda: rest_client)
