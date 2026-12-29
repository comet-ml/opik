"""JSON rendering for text that a judge model reads."""

import json
from typing import Any, Optional


def dumps(value: Any, indent: Optional[int] = None) -> str:
    """Render a value to JSON, keeping non-ASCII text readable.

    `json.dumps` turns non-ASCII letters into `\\uXXXX` by default. The judge
    then reads codes instead of words, and pays several times more tokens.

    Lone surrogates (for example half of an emoji) stay escaped, because they
    can't be encoded as UTF-8 and would fail the request to the provider.
    """
    text = json.dumps(value, indent=indent, default=str, ensure_ascii=False)
    return text.encode("utf-8", "backslashreplace").decode("utf-8")
