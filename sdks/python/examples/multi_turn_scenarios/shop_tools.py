"""The agent's tools and their production dependencies."""

import os

import httpx
import opik


class CatalogClient:
    """The supermarket catalog and basket service."""

    def __init__(self, base_url: str):
        self._http = httpx.Client(base_url=base_url, timeout=10)

    def search(self, query: str) -> list:
        return self._http.get("/products", params={"q": query}).json()

    def add_to_basket(self, product: str) -> dict:
        return self._http.post("/basket", json={"product": product}).json()

    def get_basket(self) -> dict:
        return self._http.get("/basket").json()


catalog = CatalogClient(os.environ.get("CATALOG_URL", "https://catalog.internal"))


@opik.track(type="tool")
def search_products(query: str) -> list:
    return catalog.search(query)


@opik.track(type="tool")
def add_to_basket(product: str) -> dict:
    return catalog.add_to_basket(product)


@opik.track(type="tool")
def get_basket() -> dict:
    return catalog.get_basket()
