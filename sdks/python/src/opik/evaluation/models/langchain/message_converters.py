import json
from typing import TYPE_CHECKING, Any, Dict, Iterable, List, Mapping, Union, cast

if TYPE_CHECKING:
    import langchain_core.messages

ContentType = Union[str, List[Dict[str, Any]]]


_ROLE_TO_MESSAGE_CLASS: Mapping[str, str] = {
    "system": "SystemMessage",
    "user": "HumanMessage",
    "assistant": "AIMessage",
    "human": "HumanMessage",
    "ai": "AIMessage",
}


def convert_to_langchain_messages(
    messages: Iterable[Mapping[str, Any]],
) -> List["langchain_core.messages.BaseMessage"]:
    """Convert OpenAI-style chat messages to LangChain's primitives.

    Args:
        messages: Iterable of message dictionaries in the OpenAI schema. Each
            dictionary must include a ``role`` key and a ``content`` value that is
            either a string or a list of content blocks (``{"type": ..., ...}``).
            ``content`` may be missing or ``None`` on assistant messages that
            have ``tool_calls``.

    Returns:
        A list of LangChain ``BaseMessage`` instances preserving the original
        content structure.

    Raises:
        ValueError: If a message role is unsupported or required metadata is
            missing (for example ``tool_call_id`` on ``tool`` messages, or the
            function name of a tool call).
        TypeError: If a content payload is not a string or list.
    """

    import langchain_core.messages

    role_mapping = {
        role: getattr(langchain_core.messages, class_name)
        for role, class_name in _ROLE_TO_MESSAGE_CLASS.items()
    }

    langchain_messages: List["langchain_core.messages.BaseMessage"] = []
    for message in messages:
        payload: Mapping[str, Any] = message

        # messages_to_dict may wrap the payload under "data" for some message types
        if "content" not in payload and isinstance(message.get("data"), Mapping):
            payload = message["data"]  # type: ignore[index]

        role_value = (
            message.get("role")
            or message.get("type")
            or payload.get("role")
            or payload.get("type")
        )
        if role_value is None:
            raise ValueError("Message payload must include either 'role' or 'type'")

        role = str(role_value).lower()

        tool_calls = payload.get("tool_calls") if role in ("assistant", "ai") else None

        if tool_calls and payload.get("content") is None:
            # A turn that only calls tools has no text; LangChain requires a value.
            content_raw: Any = ""
        elif "content" not in payload:
            raise ValueError("Message payload must include a 'content' field")
        else:
            content_raw = payload["content"]

        if not isinstance(content_raw, (str, list)):
            raise TypeError(
                f"Unsupported message content type {type(content_raw)!r} for role {role}"
            )

        content = cast(ContentType, content_raw)
        if tool_calls:
            langchain_messages.append(_build_tool_calling_message(content, tool_calls))
            continue

        if role in role_mapping:
            message_cls = role_mapping[role]
            langchain_messages.append(message_cls(content=content))
            continue

        if role == "tool":
            tool_call_id = payload.get("tool_call_id") or message.get("tool_call_id")
            if not isinstance(tool_call_id, str):
                raise ValueError("Tool messages must include a 'tool_call_id' field")
            langchain_messages.append(
                langchain_core.messages.ToolMessage(
                    content=content,
                    tool_call_id=tool_call_id,
                )
            )
            continue

        if role == "function":
            name = payload.get("name") or message.get("name")
            if not isinstance(name, str):
                raise ValueError("Function messages must include a 'name' field")
            langchain_messages.append(
                langchain_core.messages.FunctionMessage(
                    content=content,
                    name=name,
                )
            )
            continue

        raise ValueError(f"Unsupported message role: {role}")

    return langchain_messages


def _build_tool_calling_message(
    content: ContentType, tool_calls: List[Dict[str, Any]]
) -> "langchain_core.messages.AIMessage":
    import langchain_core.messages

    return langchain_core.messages.AIMessage(
        content=cast(Any, content),
        tool_calls=cast(Any, [_to_langchain_tool_call(call) for call in tool_calls]),
    )


def _to_langchain_tool_call(call: Mapping[str, Any]) -> Dict[str, Any]:
    if "name" in call and "args" in call:
        # Already in LangChain's own shape, as `messages_to_dict` returns it.
        return dict(call)

    function = call.get("function") or {}
    if not isinstance(function.get("name"), str):
        raise ValueError(
            "Tool calls must include a 'function' with a 'name', "
            f"got a call with keys {sorted(call)}"
        )
    return {
        "id": call.get("id"),
        "name": function["name"],
        "args": _parse_arguments(function.get("arguments")),
    }


def _parse_arguments(arguments: Any) -> Dict[str, Any]:
    if isinstance(arguments, dict):
        return arguments

    # Malformed arguments become {} as in the Anthropic adapter. LangChain's
    # `invalid_tool_calls` would keep them, but ChatBedrockConverse drops those,
    # which leaves the tool message without the call it answers.
    try:
        parsed = json.loads(arguments)
    except (TypeError, ValueError):
        return {}
    return parsed if isinstance(parsed, dict) else {}
