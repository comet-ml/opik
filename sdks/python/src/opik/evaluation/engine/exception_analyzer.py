def is_llm_provider_rate_limit_error(exception: Exception) -> bool:
    import openai

    # LiteLLM's RateLimitError subclasses openai.RateLimitError, so this also
    # covers LLM-judge metrics without importing LiteLLM, which is optional.
    is_rate_limit_error = isinstance(exception, openai.RateLimitError) or (
        hasattr(exception, "status_code") and exception.status_code == 429
    )

    return is_rate_limit_error
