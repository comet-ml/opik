import logging
from typing import Any, Dict, List, Optional

import pydantic
from openai.types.chat import chat_completion_chunk

import opik.logging_messages as logging_messages

LOGGER = logging.getLogger(__name__)

_REASONING_FIELDS = ("reasoning_content", "reasoning")


class ChatCompletionChunksAggregated(pydantic.BaseModel):
    choices: List[Dict[str, Any]]
    created: int
    id: str
    model: str
    object: str
    system_fingerprint: Optional[str]
    usage: Optional[Dict[str, Any]]


def _merge_tool_call(
    tool_calls_by_index: Dict[int, Dict[str, Any]],
    index: int,
    delta: Dict[str, Any],
) -> None:
    existing = tool_calls_by_index.get(index)
    if existing is None:
        tool_calls_by_index[index] = delta
        return

    for key in ("id", "type"):
        if not existing.get(key) and delta.get(key):
            existing[key] = delta[key]

    delta_function = delta.get("function") or {}
    existing_function = existing.setdefault("function", {})
    if not existing_function.get("name") and delta_function.get("name"):
        existing_function["name"] = delta_function["name"]
    if delta_function.get("arguments"):
        existing_function["arguments"] = (
            existing_function.get("arguments") or ""
        ) + delta_function["arguments"]


def aggregate(
    items: List[chat_completion_chunk.ChatCompletionChunk],
) -> Optional[ChatCompletionChunksAggregated]:
    # TODO: check if there are scenarios when stream contains more than one choice
    try:
        first_chunk = items[0]

        aggregated_response = {
            "choices": [{"index": 0, "message": {"role": "", "content": ""}}],
            "created": first_chunk.created,
            "id": first_chunk.id,
            "model": first_chunk.model,
            "object": "chat.completion",
            "system_fingerprint": first_chunk.system_fingerprint,
            "usage": None,
        }

        text_chunks: List[str] = []
        reasoning_chunks: Dict[str, List[str]] = {}
        tool_calls_by_index: Dict[int, Dict[str, Any]] = {}

        for chunk in items:
            # With content filtering (on by default), an Azure OpenAI stream
            # starts with a prompt-annotation chunk whose id and model are empty
            # and created is 0, so take each of these from the first chunk that
            # carries it.
            for key in ("id", "model", "created", "system_fingerprint"):
                value = getattr(chunk, key, None)
                if value and not aggregated_response[key]:
                    aggregated_response[key] = value

            if chunk.choices and chunk.choices[0].delta:
                delta = chunk.choices[0].delta

                if (
                    delta.role
                    and not aggregated_response["choices"][0]["message"]["role"]
                ):
                    aggregated_response["choices"][0]["message"]["role"] = delta.role

                if delta.content:
                    text_chunks.append(delta.content)

                # OpenAI-compatible servers (DeepSeek, vLLM, Ollama, OpenRouter...)
                # stream reasoning in a field the OpenAI SDK does not declare,
                # `reasoning_content` or `reasoning`. Keep the key the server
                # used, as a non-streamed response message carries it.
                for key in _REASONING_FIELDS:
                    reasoning = getattr(delta, key, None)
                    if isinstance(reasoning, str) and reasoning:
                        reasoning_chunks.setdefault(key, []).append(reasoning)

                if delta.tool_calls:
                    for tool_call in delta.tool_calls:
                        tool_call_payload = tool_call.model_dump(exclude_none=True)
                        # `index` orders fragments inside the stream; a
                        # non-streamed response message does not carry it, and
                        # dropping it here keeps both shapes interchangeable.
                        tool_call_payload.pop("index", None)
                        _merge_tool_call(
                            tool_calls_by_index,
                            tool_call.index,
                            tool_call_payload,
                        )

            if chunk.choices and chunk.choices[0].finish_reason:
                aggregated_response["choices"][0]["finish_reason"] = chunk.choices[
                    0
                ].finish_reason

            if chunk.usage:
                aggregated_response["usage"] = chunk.usage.model_dump()

        aggregated_response["choices"][0]["message"]["content"] = "".join(text_chunks)
        for key, chunks in reasoning_chunks.items():
            aggregated_response["choices"][0]["message"][key] = "".join(chunks)
        if tool_calls_by_index:
            aggregated_response["choices"][0]["message"]["tool_calls"] = [
                tool_calls_by_index[index] for index in sorted(tool_calls_by_index)
            ]

        result = ChatCompletionChunksAggregated(**aggregated_response)

        return result
    except Exception as exception:
        LOGGER.error(
            logging_messages.FAILED_TO_PARSE_OPENAI_STREAM_CONTENT,
            str(exception),
            exc_info=True,
        )
        return None
