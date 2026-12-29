import logging
from typing import Any, Dict, List, Optional

import pydantic

LOGGER = logging.getLogger(__name__)


class ChatStreamAggregated(pydantic.BaseModel):
    id: Optional[str]
    finish_reason: Optional[str]
    message: Dict[str, Any]
    usage: Optional[Dict[str, Any]]


def aggregate(items: List[Any]) -> Optional[ChatStreamAggregated]:
    """Fold Cohere's chat-stream events back into a chat()-shaped result.

    Cohere streams a discriminated union of events rather than deltas on a
    single object, so the text arrives via `content-delta` while the id,
    finish_reason and usage arrive on `message-start` and `message-end`.
    A tool call is its own set of events -- `tool-plan-delta`, `tool-call-start`
    and `tool-call-delta` -- and is folded onto the message here, which is where
    `chat()` reports it.
    """
    try:
        message_id: Optional[str] = None
        finish_reason: Optional[str] = None
        usage: Optional[Dict[str, Any]] = None
        text_chunks: List[str] = []
        thinking_chunks: List[str] = []
        tool_plan_chunks: List[str] = []
        tool_calls_by_index: Dict[Any, Dict[str, Any]] = {}

        for event in items:
            event_type = getattr(event, "type", None)

            if event_type == "message-start":
                message_id = getattr(event, "id", None)

            elif event_type == "content-delta":
                content = getattr(_message_of(event), "content", None)
                if content is None:
                    continue
                if content.text:
                    text_chunks.append(content.text)
                # Cohere carries reasoning in `thinking`, beside `text`. Without
                # this a reasoning model's span would show an empty answer.
                if content.thinking:
                    thinking_chunks.append(content.thinking)

            elif event_type == "tool-plan-delta":
                tool_plan = getattr(_message_of(event), "tool_plan", None)
                # an empty fragment is kept; only a missing one is skipped
                if tool_plan is not None:
                    tool_plan_chunks.append(tool_plan)

            elif event_type == "tool-call-start":
                _start_tool_call(tool_calls_by_index, event)

            elif event_type == "tool-call-delta":
                _extend_tool_call_arguments(tool_calls_by_index, event)

            elif event_type == "message-end":
                delta = getattr(event, "delta", None)
                if delta is not None:
                    finish_reason = delta.finish_reason
                    if delta.usage is not None:
                        usage = delta.usage.model_dump()

        message: Dict[str, Any] = {"role": "assistant"}
        content_blocks: List[Dict[str, Any]] = []
        if thinking_chunks:
            content_blocks.append(
                {"type": "thinking", "thinking": "".join(thinking_chunks)}
            )
        if text_chunks:
            content_blocks.append({"type": "text", "text": "".join(text_chunks)})
        if content_blocks:
            message["content"] = content_blocks
        if tool_plan_chunks:
            message["tool_plan"] = "".join(tool_plan_chunks)
        if tool_calls_by_index:
            message["tool_calls"] = list(tool_calls_by_index.values())

        return ChatStreamAggregated(
            id=message_id,
            finish_reason=finish_reason,
            message=message,
            usage=usage,
        )
    except Exception as exception:
        LOGGER.error(
            "Failed to aggregate cohere stream content, reason: %s",
            str(exception),
            exc_info=True,
        )
        return None


def _message_of(event: Any) -> Optional[Any]:
    delta = getattr(event, "delta", None)
    if delta is None:
        return None
    return getattr(delta, "message", None)


def _tool_call_slot(
    tool_calls_by_index: Dict[Any, Dict[str, Any]], index: Any
) -> Dict[str, Any]:
    if index is None:
        if tool_calls_by_index:
            return list(tool_calls_by_index.values())[-1]
        return tool_calls_by_index.setdefault(object(), {})
    return tool_calls_by_index.setdefault(index, {})


def _start_tool_call(
    tool_calls_by_index: Dict[Any, Dict[str, Any]], event: Any
) -> None:
    tool_call = getattr(_message_of(event), "tool_calls", None)
    if tool_call is None or not hasattr(tool_call, "model_dump"):
        return
    index = getattr(event, "index", None)
    if index is None:
        index = object()
    tool_calls_by_index.setdefault(index, {}).update(tool_call.model_dump(mode="json"))


def _extend_tool_call_arguments(
    tool_calls_by_index: Dict[Any, Dict[str, Any]], event: Any
) -> None:
    tool_call = getattr(_message_of(event), "tool_calls", None)
    function = getattr(tool_call, "function", None)
    arguments = getattr(function, "arguments", None)
    if not arguments:
        return
    slot = _tool_call_slot(tool_calls_by_index, getattr(event, "index", None))
    slot_function = slot.setdefault("function", {})
    slot_function["arguments"] = slot_function.get("arguments", "") + arguments
