import sys
from typing import Tuple

# Module and class name of the rate limit errors that the provider SDKs raise.
_RATE_LIMIT_ERROR_TYPES: Tuple[Tuple[str, str], ...] = (
    ("openai", "RateLimitError"),
    ("litellm.exceptions", "RateLimitError"),
)


def is_llm_provider_rate_limit_error(exception: Exception) -> bool:
    if getattr(exception, "status_code", None) == 429:
        return True

    # This runs while a metric or task error is being handled, so it imports nothing.
    # An import that fails here would replace that error. An exception can only be an
    # instance of a class whose module is already loaded, so sys.modules is enough.
    for module_name, class_name in _RATE_LIMIT_ERROR_TYPES:
        error_type = getattr(sys.modules.get(module_name), class_name, None)
        if isinstance(error_type, type) and isinstance(exception, error_type):
            return True

    return False
