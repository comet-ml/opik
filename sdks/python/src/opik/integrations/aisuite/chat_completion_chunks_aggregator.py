import logging
from typing import Any, Dict, List, Optional

import pydantic

from opik.integrations.aisuite import _streamed_tool_calls

LOGGER = logging.getLogger(__name__)


class ChatCompletionChunksAggregated(pydantic.BaseModel):
    choices: List[Dict[str, Any]]
    model: Optional[str]
    usage: Optional[Dict[str, Any]]


def aggregate(items: List[Any]) -> Optional[ChatCompletionChunksAggregated]:
    # OpenAI-format providers yield the openai SDK's chunks, the others yield
    # aisuite's own ChatCompletionChunk; both have the same fields.
    try:
        message: Dict[str, Any] = {"role": "assistant", "content": ""}
        choice: Dict[str, Any] = {"index": 0, "message": message}
        model: Optional[str] = None
        usage: Optional[Dict[str, Any]] = None
        text_chunks: List[str] = []
        tool_calls = _streamed_tool_calls.StreamedToolCalls()

        for chunk in items:
            model = model or getattr(chunk, "model", None)

            if chunk.choices:
                delta = chunk.choices[0].delta
                if delta is not None:
                    if delta.role:
                        message["role"] = delta.role
                    if delta.content:
                        text_chunks.append(delta.content)
                    for tool_call in delta.tool_calls or []:
                        tool_calls.add(tool_call)

                if chunk.choices[0].finish_reason:
                    choice["finish_reason"] = chunk.choices[0].finish_reason

            if chunk.usage is not None:
                usage = chunk.usage.model_dump(mode="json")

        message["content"] = "".join(text_chunks)
        if streamed_calls := tool_calls.to_list():
            message["tool_calls"] = streamed_calls

        return ChatCompletionChunksAggregated(
            choices=[choice], model=model, usage=usage
        )
    except Exception as exception:
        LOGGER.error(
            "Failed to aggregate aisuite stream content, reason: %s",
            str(exception),
            exc_info=True,
        )
        return None
