"""
Callers like CrewAI, LiteLLM and langchain-openai use `with_raw_response` to read
response headers, which returns the unparsed HTTP response instead of the parsed
object or the stream.
"""

from typing import Any

from openai import _legacy_response


def parse(output: Any) -> Any:
    """
    Returns what a raw response holds, and any other output as it is. openai's
    `parse()` caches its result, so the caller still gets the same object from its
    own `parse()` call.
    """
    if isinstance(output, _legacy_response.LegacyAPIResponse):
        return output.parse()

    return output


def get_stream(output: Any) -> Any:
    """
    With `stream=True`, `with_raw_response` returns a raw response that holds the
    stream. `parse()` returns that stream without reading from it.
    """
    try:
        return parse(output)
    except Exception:
        # Not a stream: a response that can't be parsed, for example because its text
        # doesn't match the requested format. The caller must get this error from its
        # own `parse()` call, not from the API call.
        return output
