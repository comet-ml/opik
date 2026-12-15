from typing import Any, Dict, Optional

from . import base_original_provider_usage


class OllamaUsage(base_original_provider_usage.BaseOriginalProviderUsage):
    """Ollama token counters, as returned on a finished chat or generate response."""

    prompt_eval_count: Optional[int]
    """Number of tokens in the prompt. Ollama leaves it out when the whole prompt was cached."""

    eval_count: Optional[int]
    """Number of tokens in the generated response."""

    def to_backend_compatible_flat_dict(self, parent_key_prefix: str) -> Dict[str, int]:
        return super().to_backend_compatible_flat_dict(parent_key_prefix)

    @classmethod
    def from_original_usage_dict(cls, usage: Dict[str, Any]) -> "OllamaUsage":
        # Both keys must be present (prompt_eval_count may be None when the prompt
        # was cached), and at least one must be set. Anything looser would let
        # `build_opik_usage_from_unknown_provider` claim other providers' usage.
        if usage.get("prompt_eval_count") is None and usage.get("eval_count") is None:
            raise ValueError(
                "Ollama usage has neither prompt_eval_count nor eval_count"
            )

        return cls(**usage)
