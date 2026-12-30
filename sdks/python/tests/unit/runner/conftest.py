import pytest

from opik.runner import registry


@pytest.fixture(autouse=True)
def _temp_home(temp_home):
    return temp_home


@pytest.fixture(autouse=True)
def clear_registry():
    registry.REGISTRY.clear()
    yield
    registry.REGISTRY.clear()
