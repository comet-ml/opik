import logging
from typing import Any, Dict, Mapping, Optional

from llama_index.core import Settings
from llama_index.core.base.llms.types import ChatResponse
from llama_index.core.callbacks import schema as llama_index_schema

import opik.llm_usage as llm_usage
from opik.types import LLMProvider, ErrorInfoDict
from opik.decorator import error_info_collector

LOGGER = logging.getLogger(__name__)

# `class_name()` of `llama_index.llms.ollama.Ollama`
_OLLAMA_LLM_CLASS_NAME = "Ollama_llm"


def get_span_input_from_events(
    event_type: llama_index_schema.CBEventType, payload: Optional[Dict[str, Any]]
) -> Optional[Dict[str, Any]]:
    if payload is None:
        return None

    payload_copy = payload.copy()

    if llama_index_schema.EventPayload.SERIALIZED in payload:
        # Remove
        payload_copy.pop(llama_index_schema.EventPayload.SERIALIZED)

    if (
        event_type == llama_index_schema.CBEventType.EMBEDDING
        and llama_index_schema.EventPayload.CHUNKS in payload_copy
    ):
        chunks = payload_copy.get(llama_index_schema.EventPayload.CHUNKS, [])
        return {"number_of_chunks": len(chunks)}

    if (
        event_type == llama_index_schema.CBEventType.NODE_PARSING
        and llama_index_schema.EventPayload.DOCUMENTS in payload_copy
    ):
        documents = payload_copy.pop(llama_index_schema.EventPayload.DOCUMENTS)
        payload_copy["documents"] = [doc.metadata for doc in documents]
        return payload_copy

    if llama_index_schema.EventPayload.QUERY_STR in payload_copy:
        return {
            llama_index_schema.EventPayload.QUERY_STR: payload_copy.get(
                llama_index_schema.EventPayload.QUERY_STR
            )
        }

    if llama_index_schema.EventPayload.MESSAGES in payload_copy:
        return {"messages": payload_copy.get(llama_index_schema.EventPayload.MESSAGES)}

    if llama_index_schema.EventPayload.PROMPT in payload_copy:
        return {"prompt": payload_copy.get(llama_index_schema.EventPayload.PROMPT)}

    if payload_copy:
        return {"input": payload_copy}
    else:
        return None


def get_span_output_from_event(
    event_type: llama_index_schema.CBEventType, payload: Optional[Dict[str, Any]]
) -> Optional[Dict[str, Any]]:
    if payload is None:
        return None

    payload_copy = payload.copy()

    if llama_index_schema.EventPayload.SERIALIZED in payload_copy:
        # Always pop Serialized from payload as it may contain LLM api keys
        payload_copy.pop(llama_index_schema.EventPayload.SERIALIZED)

    if (
        event_type == llama_index_schema.CBEventType.EMBEDDING
        and llama_index_schema.EventPayload.EMBEDDINGS in payload_copy
    ):
        embeddings: Any = payload_copy.get(llama_index_schema.EventPayload.EMBEDDINGS)
        return {"num_embeddings": len(embeddings)}

    if (
        event_type == llama_index_schema.CBEventType.NODE_PARSING
        and llama_index_schema.EventPayload.NODES in payload_copy
    ):
        nodes = payload_copy.pop(llama_index_schema.EventPayload.NODES)
        payload_copy["num_nodes"] = len(nodes)
        return {"output": payload_copy}

    if (
        event_type == llama_index_schema.CBEventType.CHUNKING
        and llama_index_schema.EventPayload.CHUNKS in payload_copy
    ):
        chunks = payload_copy.pop(llama_index_schema.EventPayload.CHUNKS)
        payload_copy["num_chunks"] = len(chunks)

    if llama_index_schema.EventPayload.COMPLETION in payload:
        return {"output": payload_copy.get(llama_index_schema.EventPayload.COMPLETION)}

    if llama_index_schema.EventPayload.RESPONSE in payload:
        response: Any = payload_copy.get(llama_index_schema.EventPayload.RESPONSE)

        # Skip streaming responses as consuming them would block the user's execution path
        if "Streaming" in type(response).__name__:
            return None

        if hasattr(response, "response"):
            return {"output": response.response}

        if hasattr(response, "message"):
            output = dict(response.message)
            if "additional_kwargs" in output:
                if "tool_calls" in output["additional_kwargs"]:
                    output["tool_calls"] = output["additional_kwargs"]["tool_calls"]

                del output["additional_kwargs"]

            return {"output": output}

    if payload_copy:
        return {"output": payload_copy}
    else:
        return None


def get_span_error_info(payload: Optional[Dict[str, Any]]) -> Optional[ErrorInfoDict]:
    """Retrieves error information from LlamaIndex if the event failed"""
    if payload is None:
        return None

    payload_copy = payload.copy()

    if llama_index_schema.EventPayload.EXCEPTION in payload_copy:
        return error_info_collector.collect(
            payload_copy[llama_index_schema.EventPayload.EXCEPTION]
        )

    return None


def get_llm_class_name(
    event_type: llama_index_schema.CBEventType, payload: Optional[Dict[str, Any]]
) -> Optional[str]:
    """Class name of the LLM that started an LLM event, from its serialized form."""
    if event_type != llama_index_schema.CBEventType.LLM or payload is None:
        return None

    serialized = payload.get(llama_index_schema.EventPayload.SERIALIZED)
    if not isinstance(serialized, Mapping):
        return None

    class_name = serialized.get("class_name")
    return class_name if isinstance(class_name, str) else None


def get_usage_data(
    payload: Optional[Dict[str, Any]],
    llm_class_name: Optional[str] = None,
) -> llm_usage.LLMUsageInfo:
    llm_usage_info = llm_usage.LLMUsageInfo()

    if payload is None or len(payload) == 0:
        return llm_usage_info

    if llm_class_name == _OLLAMA_LLM_CLASS_NAME:
        return _get_ollama_usage_data(payload)

    # The comment for LLAMAIndex version 0.12.8:
    # Here we manually parse token usage info for OpenAI only (and we could do so for other providers),
    # although we could try to use TokenCountingHandler.
    # However, TokenCountingHandler currently also supports only OpenAI models.

    try:
        llm_class_name = Settings.llm.class_name()
    except Exception:
        LOGGER.debug(
            "Could not resolve LlamaIndex Settings.llm, skipping token usage",
            exc_info=True,
        )
        return llm_usage_info

    if "openai" not in llm_class_name.lower():
        return llm_usage_info

    response: Optional[ChatResponse] = payload.get(
        llama_index_schema.EventPayload.RESPONSE
    )

    if response and hasattr(response, "raw"):
        if hasattr(response.raw, "model"):
            llm_usage_info.model = response.raw.model
            llm_usage_info.provider = LLMProvider.OPENAI
        if hasattr(response.raw, "usage"):
            usage = response.raw.usage

            # Usage can be None for LLM event end payload
            if usage is not None:
                usage_info = response.raw.usage.model_dump()
                llm_usage_info.usage = llm_usage.try_build_opik_usage_or_log_error(
                    provider=LLMProvider.OPENAI,  # TODO: check if other options are possible, this is just old behavior
                    usage=usage_info,
                    logger=LOGGER,
                    error_message="Failed to log token usage from llama_index run",
                )

    return llm_usage_info


def _get_ollama_usage_data(payload: Dict[str, Any]) -> llm_usage.LLMUsageInfo:
    # `Ollama` keeps Ollama's own response as a dict in `raw`. Only the chat
    # event has a response: `complete()` runs `chat()`, whose span carries the
    # usage, so it isn't counted twice.
    response = payload.get(llama_index_schema.EventPayload.RESPONSE)
    raw = getattr(response, "raw", None)
    if not isinstance(raw, Mapping):
        return llm_usage.LLMUsageInfo()

    llm_usage_info = llm_usage.LLMUsageInfo(provider=LLMProvider.OLLAMA)
    model = raw.get("model")
    if isinstance(model, str):
        llm_usage_info.model = model

    counters = {key: raw.get(key) for key in ("prompt_eval_count", "eval_count")}
    if any(value is not None for value in counters.values()):
        llm_usage_info.usage = llm_usage.try_build_opik_usage_or_log_error(
            provider=LLMProvider.OLLAMA,
            usage=counters,
            logger=LOGGER,
            error_message="Failed to log token usage from llama_index Ollama run",
        )

    return llm_usage_info
