"""
Legacy LangChain compatibility smoke tests.

Different LangChain releases expose ``messages_to_dict`` from different modules.
Attempt each location and fail loudly if none are available so we get signal when
new releases move the helper again.
"""

import importlib
from typing import Callable, List

import pytest

from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langchain_core.prompts import ChatPromptTemplate

from opik.evaluation.models.langchain.message_converters import (
    convert_to_langchain_messages,
)


def test_convert_to_langchain_messages_with_plain_text() -> None:
    messages = [{"role": "user", "content": "Hello world"}]

    converted = convert_to_langchain_messages(messages)

    assert len(converted) == 1
    assert converted[0].type == "human"
    assert converted[0].content == "Hello world"


def test_convert_to_langchain_messages_with_structured_content() -> None:
    structured_content = [
        {"type": "text", "text": "Describe the image"},
        {"type": "image_url", "image_url": {"url": "https://example.com/cat.png"}},
    ]

    messages = [{"role": "user", "content": structured_content}]
    converted = convert_to_langchain_messages(messages)

    assert len(converted) == 1
    assert converted[0].type == "human"
    assert converted[0].content == structured_content


def test_convert_to_langchain_messages_supports_tool_role() -> None:
    message = {
        "role": "tool",
        "content": "tool output",
        "tool_call_id": "call-1",
    }

    converted = convert_to_langchain_messages([message])

    assert len(converted) == 1
    assert converted[0].type == "tool"
    assert converted[0].content == "tool output"


TOOL_CALL = {
    "id": "call-1",
    "type": "function",
    "function": {"name": "get_weather", "arguments": '{"city": "Paris"}'},
}


@pytest.mark.parametrize(
    "content_fields, expected_content",
    [({}, ""), ({"content": None}, ""), ({"content": "Checking"}, "Checking")],
)
def test_convert_to_langchain_messages__assistant_with_tool_calls__calls_are_kept(
    content_fields, expected_content
) -> None:
    message = {"role": "assistant", "tool_calls": [TOOL_CALL], **content_fields}

    (converted,) = convert_to_langchain_messages([message])

    assert converted == AIMessage(
        content=expected_content,
        tool_calls=[{"id": "call-1", "name": "get_weather", "args": {"city": "Paris"}}],
    )


@pytest.mark.parametrize("arguments", ['{"city": "Par', '["Paris"]'])
def test_convert_to_langchain_messages__arguments_not_a_json_object__call_is_kept_without_them(
    arguments,
) -> None:
    call = {**TOOL_CALL, "function": {"name": "get_weather", "arguments": arguments}}

    (converted,) = convert_to_langchain_messages(
        [{"role": "assistant", "tool_calls": [call]}]
    )

    (converted_call,) = converted.tool_calls
    assert converted_call["id"] == "call-1"
    assert converted_call["name"] == "get_weather"
    assert converted_call["args"] == {}


def test_convert_to_langchain_messages__arguments_already_a_dict__arguments_are_kept() -> (
    None
):
    function = {"name": "get_weather", "arguments": {"city": "Paris"}}

    (converted,) = convert_to_langchain_messages(
        [{"role": "assistant", "tool_calls": [{**TOOL_CALL, "function": function}]}]
    )

    assert converted.tool_calls[0]["args"] == {"city": "Paris"}


def test_convert_to_langchain_messages__tool_call_without_id__call_is_kept() -> None:
    call = {"type": "function", "function": TOOL_CALL["function"]}

    (converted,) = convert_to_langchain_messages(
        [{"role": "assistant", "content": "Checking", "tool_calls": [call]}]
    )

    assert converted.tool_calls[0]["name"] == "get_weather"
    assert converted.tool_calls[0]["id"] is None


@pytest.mark.parametrize(
    "call",
    [
        {"id": "call-1", "type": "custom", "custom": {"name": "run", "input": "ls"}},
        {"id": "call-1", "type": "function", "function": {"arguments": "{}"}},
    ],
)
def test_convert_to_langchain_messages__tool_call_without_function_name__raises(
    call,
) -> None:
    with pytest.raises(ValueError, match="Tool calls must include a 'function'"):
        convert_to_langchain_messages(
            [{"role": "assistant", "content": "Checking", "tool_calls": [call]}]
        )


@pytest.mark.parametrize("content_fields", [{}, {"content": None}])
def test_convert_to_langchain_messages__no_content_and_no_tool_calls__raises(
    content_fields,
) -> None:
    with pytest.raises((ValueError, TypeError)):
        convert_to_langchain_messages([{"role": "assistant", **content_fields}])


def test_convert_to_langchain_messages_supports_function_role() -> None:
    message = {
        "role": "function",
        "name": "lookup",
        "content": "{}",
    }

    converted = convert_to_langchain_messages([message])

    assert len(converted) == 1
    assert converted[0].type == "function"
    assert converted[0].content == "{}"


def test_convert_to_langchain_messages_validates_required_metadata() -> None:
    tool_message = {"role": "tool", "content": "ignored"}
    function_message = {"role": "function", "content": "{}"}

    with pytest.raises(ValueError):
        convert_to_langchain_messages([tool_message])

    with pytest.raises(ValueError):
        convert_to_langchain_messages([function_message])


def test_convert_to_langchain_messages_rejects_unknown_roles() -> None:
    with pytest.raises(ValueError):
        convert_to_langchain_messages([{"role": "critic", "content": "text"}])


def _resolve_messages_to_dict() -> Callable[[List[HumanMessage]], List[dict]]:
    candidates = [
        ("langchain.schema", "messages_to_dict"),
        ("langchain_core.messages.utils", "messages_to_dict"),
        ("langchain_core.messages", "messages_to_dict"),
    ]

    for module_name, attr in candidates:
        try:
            module = importlib.import_module(module_name)
            fn = getattr(module, attr, None)
            if fn is not None:
                return fn  # type: ignore[return-value]
        except ModuleNotFoundError:
            continue

    raise ImportError(
        "LangChain messages_to_dict helper not available; please upgrade langchain-core"
    )


messages_to_dict = _resolve_messages_to_dict()


def test_convert_to_langchain_messages_accepts_langchain_message_objects() -> None:
    langchain_messages = [
        SystemMessage(content="You are an assistant."),
        HumanMessage(content="Describe the weather in Paris."),
    ]

    converted = convert_to_langchain_messages(messages_to_dict(langchain_messages))

    assert len(converted) == 2
    assert converted[0].type == "system"
    assert converted[1].type == "human"
    assert converted[1].content == "Describe the weather in Paris."


def test_convert_to_langchain_messages__messages_to_dict_with_tool_calls__calls_are_kept() -> (
    None
):
    message = AIMessage(
        content="",
        tool_calls=[{"id": "call-1", "name": "get_weather", "args": {"city": "Paris"}}],
    )

    (converted,) = convert_to_langchain_messages(messages_to_dict([message]))

    assert converted.tool_calls == message.tool_calls


def test_convert_to_langchain_messages_handles_chat_prompt_template() -> None:
    prompt = ChatPromptTemplate.from_messages(
        [
            ("system", "You are a helpful assistant."),
            (
                "user",
                [
                    {"type": "text", "text": "Describe the following image."},
                    {
                        "type": "image_url",
                        "image_url": {
                            "url": "https://python.langchain.com/img/phone_handoff.jpeg",
                            "detail": "high",
                        },
                    },
                ],
            ),
        ]
    )

    rendered = prompt.invoke({})
    converted = convert_to_langchain_messages(messages_to_dict(rendered.messages))

    assert len(converted) == 2
    assert converted[1].type == "human"
    human_content = converted[1].content
    assert isinstance(human_content, list)
    assert human_content[1]["image_url"]["detail"] == "high"
