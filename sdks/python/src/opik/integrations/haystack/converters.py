import functools
import importlib.metadata
import logging
from typing import Any, Dict, Union

import haystack.dataclasses

import opik.semantic_version as semantic_version

LOGGER = logging.getLogger(__name__)


def convert_message_to_openai_format(
    message: haystack.dataclasses.ChatMessage,
) -> Union[Dict[str, Any], haystack.dataclasses.ChatMessage]:
    """
    Converts a message to the OpenAI format for logging. Never raises: Haystack
    sets content tags in the middle of the user's run, so an error here would
    fail the run itself.
    """
    try:
        return _to_openai_dict_format(message)
    except Exception:
        # The OpenAI format cannot express every message (an image returned by a
        # tool, for example), so Haystack's own serialization is logged instead.
        LOGGER.debug(
            "Failed to convert a Haystack message to the OpenAI format, "
            "logging ChatMessage.to_dict() instead",
            exc_info=True,
        )

    try:
        return message.to_dict()
    except Exception:
        LOGGER.debug(
            "Failed to serialize a Haystack message, logging it as it is",
            exc_info=True,
        )
        return message


def _to_openai_dict_format(
    message: haystack.dataclasses.ChatMessage,
) -> Dict[str, Any]:
    if _haystack_version_less_than("2.9.0"):
        # 2.8.1 and less use _convert_message_to_openai_format function
        from haystack.components.generators.openai import (
            _convert_message_to_openai_format,
        )

        return _convert_message_to_openai_format(message=message)

    if _haystack_version_less_than("2.15.0"):
        # 2.9.0 introduced to_openai_dict_format
        return message.to_openai_dict_format()

    # 2.15.0 introduced require_tool_call_ids. The message is logged, not sent
    # to OpenAI, so a tool call without an id (Ollama and Gemini can return
    # one) is fine.
    return message.to_openai_dict_format(require_tool_call_ids=False)


@functools.lru_cache
def _haystack_version_less_than(version: str) -> bool:
    haystack_version = importlib.metadata.version("haystack-ai")
    result = semantic_version.SemanticVersion.parse(haystack_version) < version  # type: ignore

    return result
