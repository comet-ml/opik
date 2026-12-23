import logging
from typing import Any, Dict, List, Optional

import litellm.types.utils

from opik.integrations.litellm import _streamed_tool_calls

LOGGER = logging.getLogger(__name__)


def _initialize_aggregated_response(
    first_chunk: litellm.types.utils.ModelResponse,
) -> Dict[str, Any]:
    return {
        "choices": [],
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


class _StreamedChoice:
    """Reassembles one choice of the stream from its deltas."""

    def __init__(self, index: int) -> None:
        self._index = index
        self._role = ""
        self._finish_reason: Optional[str] = None
        self._text_chunks: List[str] = []
        self._reasoning_chunks: List[str] = []
        self._tool_calls = _streamed_tool_calls.StreamedToolCalls()

    def add(self, choice: Any) -> None:
        if hasattr(choice, "delta") and choice.delta:
            delta = choice.delta

            self._role = _extract_role_from_delta(delta, self._role)

            content = _extract_content_from_delta(delta)
            if content:
                self._text_chunks.append(content)

            # LiteLLM normalises provider reasoning (e.g. DeepSeek, Anthropic
            # thinking, Gemini) to `reasoning_content` deltas; a non-streamed
            # response message carries the joined text.
            reasoning = getattr(delta, "reasoning_content", None)
            if isinstance(reasoning, str) and reasoning:
                self._reasoning_chunks.append(reasoning)

            for tool_call in getattr(delta, "tool_calls", None) or []:
                self._tool_calls.add(tool_call)

        finish_reason = _extract_finish_reason_from_choice(choice)
        if finish_reason:
            self._finish_reason = finish_reason

    def to_dict(self) -> Dict[str, Any]:
        message: Dict[str, Any] = {
            "role": self._role,
            "content": "".join(self._text_chunks),
        }
        if self._reasoning_chunks:
            message["reasoning_content"] = "".join(self._reasoning_chunks)
        if tool_calls := self._tool_calls.to_list():
            message["tool_calls"] = tool_calls

        result: Dict[str, Any] = {"index": self._index, "message": message}
        if self._finish_reason:
            result["finish_reason"] = self._finish_reason
        return result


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

    With ``n`` > 1 the deltas of the choices arrive interleaved, so each choice is
    reassembled on its own by ``choice.index``.
    """
    try:
        if not items:
            return None

        aggregated_response = _initialize_aggregated_response(items[0])
        choices_by_index: Dict[int, _StreamedChoice] = {}

        for chunk in items:
            if not hasattr(chunk, "choices") or not chunk.choices:
                continue

            for choice in chunk.choices:
                index = getattr(choice, "index", None) or 0
                if index not in choices_by_index:
                    choices_by_index[index] = _StreamedChoice(index)
                choices_by_index[index].add(choice)

            chunk_usage = _extract_usage_from_chunk(chunk)
            if chunk_usage:
                aggregated_response["usage"] = chunk_usage

        if not choices_by_index:
            choices_by_index[0] = _StreamedChoice(0)
        aggregated_response["choices"] = [
            choices_by_index[index].to_dict() for index in sorted(choices_by_index)
        ]
        return litellm.types.utils.ModelResponse(**aggregated_response)

    except Exception as exception:
        LOGGER.error(
            "Failed to aggregate LiteLLM streaming chunks: %s",
            str(exception),
            exc_info=True,
        )
        return None
