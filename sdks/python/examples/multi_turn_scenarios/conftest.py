"""Test doubles shared by the scenario tests.

The agent runs as in production. The tests replace its catalog service with a
fake that follows each test case's `world`.

Run the tests from this folder. The agent calls Anthropic, and the default
LLM judge and simulated user call OpenAI:
    pip install "opik[evaluation]" anthropic pyyaml pytest
    export ANTHROPIC_API_KEY=... OPENAI_API_KEY=...
    pytest -s
"""

from collections import defaultdict
from unittest import mock

import pytest

from opik import opik_context

import shop_tools

CATALOG = [
    {"name": "spaghetti", "category": "pasta", "gluten_free": False},
    {"name": "penne", "category": "pasta", "gluten_free": False},
    {"name": "fusilli", "category": "pasta", "gluten_free": False},
    {"name": "gluten-free penne", "category": "pasta", "gluten_free": True},
    {"name": "oat milk", "category": "dairy alternatives", "gluten_free": True},
]


def current_test_case() -> dict:
    """Each conversation is one trace, and its input holds the test case."""
    return opik_context.get_current_trace_data().input


class FakeCatalog:
    """The catalog of the test case's world, with one basket per conversation."""

    def __init__(self):
        self._baskets: dict[str, list] = defaultdict(list)

    def _basket(self) -> list:
        return self._baskets[opik_context.get_current_trace_data().id]

    def _out_of_stock(self) -> set:
        return set(current_test_case().get("world", {}).get("out_of_stock", []))

    def search(self, query: str) -> list:
        words = query.lower().split()
        return [
            {**product, "in_stock": product["name"] not in self._out_of_stock()}
            for product in CATALOG
            if any(w in product["name"] or w in product["category"] for w in words)
        ]

    def add_to_basket(self, product: str) -> dict:
        if product.lower() in self._out_of_stock():
            return {"error": f"{product} is out of stock"}
        self._basket().append(product)
        return {"added": product, "basket": self._basket()}

    def get_basket(self) -> dict:
        return {"basket": self._basket()}


@pytest.fixture
def simulated_world():
    with mock.patch.object(shop_tools, "catalog", FakeCatalog()):
        yield
