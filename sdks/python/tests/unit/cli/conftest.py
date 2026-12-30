import pytest


@pytest.fixture(autouse=True)
def _temp_home(temp_home):
    return temp_home
