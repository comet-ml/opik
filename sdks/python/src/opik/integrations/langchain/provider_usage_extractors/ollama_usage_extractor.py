import logging
from typing import Any, Dict, List, Optional

import opik
from opik import _logging as opik_logging
from opik import llm_usage, logging_messages
from . import provider_usage_extractor_protocol
from .langchain_run_helpers import helpers

LOGGER = logging.getLogger(__name__)

_OLLAMA_CLASS_NAMES = {"ChatOllama", "OllamaLLM"}


class OllamaUsageExtractor(
    provider_usage_extractor_protocol.ProviderUsageExtractorProtocol
):
    PROVIDER = opik.LLMProvider.OLLAMA

    def is_provider_run(self, run_dict: Dict[str, Any]) -> bool:
        try:
            ls_metadata = helpers.try_get_ls_metadata(run_dict)
            if ls_metadata is not None and ls_metadata.provider == self.PROVIDER.value:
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
            provider=self.PROVIDER,
            model=_try_get_model_name(run_dict),
            usage=_try_get_token_usage(run_dict),
        )


def _try_get_token_usage(run_dict: Dict[str, Any]) -> Optional[llm_usage.OpikUsage]:
    try:
        if (token_usage := helpers.try_get_token_usage(run_dict)) is not None:
            return llm_usage.OpikUsage.from_ollama_dict(
                token_usage.map_to_ollama_usage()
            )

        # Read Ollama's own counters from the generation info when there is no
        # `usage_metadata`: OllamaLLM returns no message to carry it, and
        # ChatOllama sets none when either counter is missing (a cached prompt).
        generation_info = _try_get_generation_info(run_dict)
        if generation_info is not None and (
            generation_info.get("prompt_eval_count") is not None
            or generation_info.get("eval_count") is not None
        ):
            return llm_usage.OpikUsage.from_ollama_dict(
                {
                    "prompt_eval_count": generation_info.get("prompt_eval_count"),
                    "eval_count": generation_info.get("eval_count"),
                }
            )

        opik_logging.log_once_at_level(
            logging.WARNING,
            logging_messages.FAILED_TO_EXTRACT_TOKEN_USAGE_FROM_PRESUMABLY_LANGCHAIN_OLLAMA_LLM_RUN,
            LOGGER,
        )

    except Exception:
        LOGGER.warning(
            logging_messages.FAILED_TO_EXTRACT_TOKEN_USAGE_FROM_PRESUMABLY_LANGCHAIN_OLLAMA_LLM_RUN,
            exc_info=True,
        )

    return None


def _try_get_generation_info(run_dict: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    try:
        generation_info = run_dict["outputs"]["generations"][-1][-1]["generation_info"]
    except (IndexError, KeyError, TypeError):
        return None

    return generation_info if isinstance(generation_info, dict) else None


def _try_get_model_name(run_dict: Dict[str, Any]) -> Optional[str]:
    ls_metadata = helpers.try_get_ls_metadata(run_dict)
    if ls_metadata is not None and ls_metadata.model:
        return ls_metadata.model

    generation_info = _try_get_generation_info(run_dict)
    model = generation_info.get("model") if generation_info is not None else None

    return model if isinstance(model, str) else None
