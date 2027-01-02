"""
Callers use `with_raw_response` to read response headers, for example the rate limit
ones. It returns the unparsed HTTP response instead of the parsed message or the stream.
"""

import inspect
from typing import Any, Coroutine

# The request header that anthropic uses to mark the response mode
_RAW_RESPONSE_HEADER = "X-Stainless-Raw-Response"
# anthropic < 1.0 marks the requests of `messages.with_raw_response` with "true"
_RAW_RESPONSE_HEADER_VALUES = ("raw", "true")


def parse(output: Any) -> Any:
    """
    Returns what a raw response holds, and any other output as it is. anthropic's
    `parse()` caches its result, so the caller still gets the same object from its
    own `parse()` call.
    """
    if not _is_raw_response(output):
        return output

    parsed = output.parse()
    if inspect.iscoroutine(parsed):
        return _get_result_without_awaiting(parsed)

    return parsed


def try_parse(output: Any) -> Any:
    """
    Like `parse()`, but returns a raw response as it is when it can't be parsed, for
    example because its text doesn't match the requested format. The caller must get
    that error from its own `parse()` call, not from the API call.

    With `stream=True`, a raw response holds the stream, and parsing it doesn't read
    from the stream.
    """
    try:
        return parse(output)
    except Exception:
        return output


def parse_or_get_text(output: Any) -> Any:
    """
    Like `parse()`, but returns the body as text when a raw response can't be parsed,
    which is also what anthropic's `parse()` returns for a body that isn't JSON.
    """
    try:
        return parse(output)
    except Exception:
        return output.http_response.text


def _is_raw_response(output: Any) -> bool:
    """
    `with_streaming_response` returns the same class, but leaves reading the body to
    the caller, so parsing its response here would take the body away from the caller.
    Only the request header tells the two apart.
    """
    http_response = getattr(output, "http_response", None)
    if http_response is None:
        return False

    header = http_response.request.headers.get(_RAW_RESPONSE_HEADER)
    return header in _RAW_RESPONSE_HEADER_VALUES


def _get_result_without_awaiting(coroutine: Coroutine[Any, Any, Any]) -> Any:
    """
    The async client's `parse()` is a coroutine, while the decorator hooks are sync.
    The client has already read the body of a raw response, so that coroutine has
    nothing to wait for and finishes in one step.
    """
    try:
        coroutine.send(None)
    except StopIteration as finished:
        return finished.value

    coroutine.close()
    raise RuntimeError("Parsing the raw response requires waiting for its body")
