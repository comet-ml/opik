import logging
from typing import Any, Dict, List, Optional

import pydantic
from openai.types.chat import chat_completion_chunk

import opik.logging_messages as logging_messages
from opik.integrations.openai import _streamed_tool_calls

LOGGER = logging.getLogger(__name__)

_REASONING_FIELDS = ("reasoning_content", "reasoning")


class ChatCompletionChunksAggregated(pydantic.BaseModel):
    choices: List[Dict[str, Any]]
    created: int
    id: str
    model: str
    object: str
    service_tier: Optional[str]
    system_fingerprint: Optional[str]
    usage: Optional[Dict[str, Any]]


def aggregate(
    items: List[chat_completion_chunk.ChatCompletionChunk],
) -> Optional[ChatCompletionChunksAggregated]:
    try:
        first_chunk = items[0]

        aggregated_response: Dict[str, Any] = {
            "choices": [],
            "created": first_chunk.created,
            "id": first_chunk.id,
            "model": first_chunk.model,
            "object": "chat.completion",
            "service_tier": None,
            "system_fingerprint": first_chunk.system_fingerprint,
            "usage": None,
        }

        # With `n` > 1 every chunk carries the delta of one choice, named by
        # `choice.index`, so each choice is reassembled on its own.
        choices_by_index: Dict[int, Dict[str, Any]] = {}
        text_chunks_by_index: Dict[int, List[str]] = {}
        logprobs_by_index: Dict[int, Dict[str, Optional[List[Dict[str, Any]]]]] = {}
        reasoning_chunks_by_index: Dict[int, Dict[str, List[str]]] = {}
        tool_calls_by_choice: Dict[int, _streamed_tool_calls.StreamedToolCalls] = {}

        for chunk in items:
            # With content filtering (on by default), an Azure OpenAI stream
            # starts with a prompt-annotation chunk whose id and model are empty
            # and created is 0, so take each of these from the first chunk that
            # carries it.
            for key in ("id", "model", "created", "system_fingerprint"):
                value = getattr(chunk, key, None)
                if value and not aggregated_response[key]:
                    aggregated_response[key] = value

            service_tier = getattr(chunk, "service_tier", None)
            if (
                isinstance(service_tier, str)
                and service_tier
                and aggregated_response["service_tier"] is None
            ):
                aggregated_response["service_tier"] = service_tier

            for choice in chunk.choices or []:
                choice_index = choice.index or 0
                aggregated_choice = choices_by_index.setdefault(
                    choice_index,
                    {"index": choice_index, "message": {"role": "", "content": ""}},
                )
                message = aggregated_choice["message"]
                delta = choice.delta

                choice_logprobs: Any = getattr(choice, "logprobs", None)
                if isinstance(choice_logprobs, pydantic.BaseModel):
                    chunk_logprobs = choice_logprobs.model_dump()
                elif isinstance(choice_logprobs, dict):
                    chunk_logprobs = choice_logprobs
                else:
                    chunk_logprobs = None

                if chunk_logprobs is not None:
                    aggregated_logprobs = logprobs_by_index.setdefault(
                        choice_index,
                        {"content": None, "refusal": None},
                    )
                    for key in ("content", "refusal"):
                        tokens = chunk_logprobs.get(key)
                        if not isinstance(tokens, list):
                            continue
                        existing_tokens = aggregated_logprobs[key]
                        if existing_tokens is None:
                            aggregated_logprobs[key] = list(tokens)
                        else:
                            existing_tokens.extend(tokens)

                if delta:
                    if delta.role and not message["role"]:
                        message["role"] = delta.role

                    if delta.content:
                        text_chunks_by_index.setdefault(choice_index, []).append(
                            delta.content
                        )

                    # OpenAI-compatible servers (DeepSeek, vLLM, Ollama,
                    # OpenRouter...) stream reasoning in a field the OpenAI SDK
                    # does not declare, `reasoning_content` or `reasoning`. Keep
                    # the key the server used, as a non-streamed response
                    # message carries it.
                    for key in _REASONING_FIELDS:
                        reasoning = getattr(delta, key, None)
                        if isinstance(reasoning, str) and reasoning:
                            reasoning_chunks_by_index.setdefault(
                                choice_index, {}
                            ).setdefault(key, []).append(reasoning)

                    if delta.tool_calls:
                        tool_calls = tool_calls_by_choice.setdefault(
                            choice_index, _streamed_tool_calls.StreamedToolCalls()
                        )
                        for tool_call in delta.tool_calls:
                            tool_calls.add(tool_call)

                if choice.finish_reason:
                    aggregated_choice["finish_reason"] = choice.finish_reason

            if chunk.usage:
                aggregated_response["usage"] = chunk.usage.model_dump()

        if not choices_by_index:
            choices_by_index[0] = {
                "index": 0,
                "message": {"role": "", "content": ""},
            }

        for choice_index in sorted(choices_by_index):
            aggregated_choice = choices_by_index[choice_index]
            message = aggregated_choice["message"]
            message["content"] = "".join(text_chunks_by_index.get(choice_index, []))
            if choice_index in logprobs_by_index:
                aggregated_choice["logprobs"] = logprobs_by_index[choice_index]
            for key, chunks in reasoning_chunks_by_index.get(choice_index, {}).items():
                message[key] = "".join(chunks)
            if choice_index in tool_calls_by_choice:
                message["tool_calls"] = tool_calls_by_choice[choice_index].to_list()
            aggregated_response["choices"].append(aggregated_choice)

        result = ChatCompletionChunksAggregated(**aggregated_response)

        return result
    except Exception as exception:
        LOGGER.error(
            logging_messages.FAILED_TO_PARSE_OPENAI_STREAM_CONTENT,
            str(exception),
            exc_info=True,
        )
        return None
