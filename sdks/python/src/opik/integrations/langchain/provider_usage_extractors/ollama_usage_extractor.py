import logging
from typing import Any, Dict, List, Optional

from opik import _logging as opik_logging
from opik import llm_usage
from . import provider_usage_extractor_protocol
from .langchain_run_helpers import helpers

LOGGER = logging.getLogger(__name__)

# Matches the provider name that the native ``track_ollama`` integration logs.
_OLLAMA_PROVIDER = "ollama"

_OLLAMA_CLASS_NAMES = {"ChatOllama", "OllamaLLM"}


class OllamaUsageExtractor(
    provider_usage_extractor_protocol.ProviderUsageExtractorProtocol
):
    PROVIDER = _OLLAMA_PROVIDER

    def is_provider_run(self, run_dict: Dict[str, Any]) -> bool:
        try:
            ls_metadata = helpers.try_get_ls_metadata(run_dict)
            if ls_metadata is not None and ls_metadata.provider == _OLLAMA_PROVIDER:
                return True

            class_id: List[str] = (run_dict.get("serialized") or {}).get("id") or []
            return len(class_id) > 0 and class_id[-1] in _OLLAMA_CLASS_NAMES

        except Exception:
            LOGGER.debug(
                "Failed to check if Run instance is from Ollama LLM, returning False.",
                exc_info=True,
            )
            return False

    def get_llm_usage_info(self, run_dict: Dict[str, Any]) -> llm_usage.LLMUsageInfo:
        return llm_usage.LLMUsageInfo(
            provider=_OLLAMA_PROVIDER,
            model=_try_get_model_name(run_dict),
            usage=_try_get_token_usage(run_dict),
        )


def _try_get_token_usage(run_dict: Dict[str, Any]) -> Optional[llm_usage.OpikUsage]:
    # OllamaLLM returns no message to carry `usage_metadata`, so its usage is read
    # from Ollama's own counters in the generation info instead.
    try:
        if (token_usage := helpers.try_get_token_usage(run_dict)) is not None:
            return llm_usage.OpikUsage.from_unknown_usage_dict(
                token_usage.map_to_openai_completions_usage()
            )

        if (usage := _try_get_ollama_counters(run_dict)) is not None:
            return llm_usage.OpikUsage.from_unknown_usage_dict(usage)

        opik_logging.log_once_at_level(
            logging.WARNING,
            "Failed to extract token usage from presumably Ollama LLM langchain run.",
            LOGGER,
        )

    except Exception:
        LOGGER.warning(
            "Failed to extract token usage from presumably Ollama LLM langchain run.",
            exc_info=True,
        )

    return None


def _try_get_ollama_counters(run_dict: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    try:
        generation_info = run_dict["outputs"]["generations"][-1][-1]["generation_info"]
    except (IndexError, KeyError, TypeError):
        return None

    if not isinstance(generation_info, dict):
        return None

    prompt_tokens = generation_info.get("prompt_eval_count")
    completion_tokens = generation_info.get("eval_count")
    if prompt_tokens is None and completion_tokens is None:
        return None

    return {
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "prompt_eval_count": prompt_tokens,
        "eval_count": completion_tokens,
    }


def _try_get_model_name(run_dict: Dict[str, Any]) -> Optional[str]:
    ls_metadata = helpers.try_get_ls_metadata(run_dict)
    if ls_metadata is not None and ls_metadata.model:
        return ls_metadata.model

    try:
        generation_info = run_dict["outputs"]["generations"][-1][-1]["generation_info"]
        model = generation_info.get("model")
    except (IndexError, KeyError, TypeError, AttributeError):
        return None

    return model if isinstance(model, str) else None
