from typing import Any, Dict

# Logged as `web_search_requests`, so a custom rate on that key prices the searches.
WEB_SEARCH_REQUESTS_USAGE_KEY = "web_search_requests"


def with_web_search_requests(
    usage: Dict[str, Any], response: Dict[str, Any]
) -> Dict[str, Any]:
    web_search_requests = _billable_web_search_requests(response)
    if web_search_requests == 0:
        return usage
    return {**usage, WEB_SEARCH_REQUESTS_USAGE_KEY: web_search_requests}


def _billable_web_search_requests(response: Dict[str, Any]) -> int:
    tool_usage = response.get("tool_usage") or {}
    num_requests = (tool_usage.get("web_search") or {}).get("num_requests")
    if isinstance(num_requests, int):
        return num_requests

    # Older responses have no `tool_usage`. Only `search` actions are billed:
    # `open_page` and `find_in_page` are free.
    return sum(
        1
        for item in response.get("output") or []
        if isinstance(item, dict)
        and item.get("type") == "web_search_call"
        and (item.get("action") or {}).get("type") == "search"
    )
