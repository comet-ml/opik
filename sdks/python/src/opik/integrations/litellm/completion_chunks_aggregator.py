import logging
from typing import Any, Dict, List, Optional

import litellm.types.utils

from opik.integrations.litellm import _streamed_tool_calls

LOGGER = logging.getLogger(__name__)


def _initialize_aggregated_response(
    first_chunk: litellm.types.utils.ModelResponse,
) -> Dict[str, Any]:
    return {
        "choices": [{"index": 0, "message": {"role": "", "content": ""}}],
        "created": getattr(first_chunk, "created", 0),
        "id": getattr(first_chunk, "id", ""),
        "model": getattr(first_chunk, "model", ""),
        "object": "chat.completion",
        "system_fingerprint": getattr(first_chunk, "system_fingerprint", None),
        "usage": None,
    }


def _extract_role_from_delta(delta: Any, current_role: str) -> str:
    if hasattr(delta, "role") and delta.role and not current_role:
        return delta.role
    return current_role


def _extract_content_from_delta(delta: Any) -> Optional[str]:
    if hasattr(delta, "content") and delta.content:
        return delta.content
    return None


def _extract_finish_reason_from_choice(choice: Any) -> Optional[str]:
    if hasattr(choice, "finish_reason") and choice.finish_reason:
        return choice.finish_reason
    return None


def _extract_usage_from_chunk(
    chunk: litellm.types.utils.ModelResponse,
) -> Optional[Dict[str, Any]]:
    if not hasattr(chunk, "usage") or chunk.usage is None:
        return None

    try:
        if hasattr(chunk.usage, "model_dump"):
            usage_dict = chunk.usage.model_dump()
        elif hasattr(chunk.usage, "dict"):
            usage_dict = chunk.usage.dict()
        elif isinstance(chunk.usage, dict):
            usage_dict = chunk.usage
        else:
            return None

        if usage_dict and isinstance(usage_dict, dict):
            filtered_usage = {k: v for k, v in usage_dict.items() if v is not None}
            return filtered_usage if filtered_usage else None
        return None
    except Exception as exception:
        LOGGER.debug(
            "Error extracting usage from streaming chunk: %s",
            str(exception),
            exc_info=True,
        )
        return None


def aggregate(
    items: List[litellm.types.utils.ModelResponse],
) -> Optional[litellm.types.utils.ModelResponse]:
    """Combine the chunks of a streamed completion into one ``ModelResponse``.

    Text deltas are joined into ``message["content"]`` and reasoning deltas into
    ``message["reasoning_content"]``. Tool call fragments are merged into
    ``message["tool_calls"]`` by their ``index`` (a fragment without one
    continues the call with the same ``id``, or opens a new call), their
    ``function.arguments`` are concatenated, and the calls are returned in index
    order. A stream without tool calls leaves ``tool_calls`` unset.
    """
    try:
        if not items:
            return None

        aggregated_response = _initialize_aggregated_response(items[0])
        text_chunks: List[str] = []
        refusal_chunks: List[str] = []
        reasoning_chunks: List[str] = []
        tool_calls = _streamed_tool_calls.StreamedToolCalls()

        for chunk in items:
            if not hasattr(chunk, "choices") or not chunk.choices:
                continue

            choice = chunk.choices[0]

            if hasattr(choice, "delta") and choice.delta:
                delta = choice.delta

                current_role = aggregated_response["choices"][0]["message"]["role"]
                aggregated_response["choices"][0]["message"]["role"] = (
                    _extract_role_from_delta(delta, current_role)
                )

                content = _extract_content_from_delta(delta)
                if content:
                    text_chunks.append(content)

                # A refusal streams in `delta.refusal`, not `delta.content`;
                # keep the fragments so the trace does not record an empty
                # assistant message for a declined request.
                refusal = getattr(delta, "refusal", None)
                if isinstance(refusal, str) and refusal:
                    refusal_chunks.append(refusal)

                # LiteLLM normalises provider reasoning (e.g. DeepSeek, Anthropic
                # thinking, Gemini) to `reasoning_content` deltas; a non-streamed
                # response message carries the joined text.
                reasoning = getattr(delta, "reasoning_content", None)
                if isinstance(reasoning, str) and reasoning:
                    reasoning_chunks.append(reasoning)

                for tool_call in getattr(delta, "tool_calls", None) or []:
                    tool_calls.add(tool_call)

            finish_reason = _extract_finish_reason_from_choice(choice)
            if finish_reason:
                aggregated_response["choices"][0]["finish_reason"] = finish_reason

            chunk_usage = _extract_usage_from_chunk(chunk)
            if chunk_usage:
                aggregated_response["usage"] = chunk_usage

        aggregated_response["choices"][0]["message"]["content"] = "".join(text_chunks)
        if refusal_chunks:
            aggregated_response["choices"][0]["message"]["refusal"] = "".join(
                refusal_chunks
            )
            if not text_chunks:
                # Match the non-streamed shape: `content: null` for a
                # refusal-only message.
                aggregated_response["choices"][0]["message"]["content"] = None
        if reasoning_chunks:
            aggregated_response["choices"][0]["message"]["reasoning_content"] = "".join(
                reasoning_chunks
            )
        if aggregated_tool_calls := tool_calls.to_list():
            aggregated_response["choices"][0]["message"]["tool_calls"] = (
                aggregated_tool_calls
            )
        return litellm.types.utils.ModelResponse(**aggregated_response)

    except Exception as exception:
        LOGGER.error(
            "Failed to aggregate LiteLLM streaming chunks: %s",
            str(exception),
            exc_info=True,
        )
        return None
