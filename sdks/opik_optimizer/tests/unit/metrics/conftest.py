import pytest

from opik_optimizer.metrics.task_span import span_cost


@pytest.fixture(autouse=True)
def opik_unreachable(monkeypatch: pytest.MonkeyPatch) -> None:
    def unreachable() -> None:
        raise ConnectionError("no Opik backend in unit tests")

    monkeypatch.setattr(span_cost, "_opik_rest_client", unreachable)
