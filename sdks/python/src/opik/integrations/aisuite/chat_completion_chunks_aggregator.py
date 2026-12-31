import logging
from typing import Any, Dict, List, Optional

import pydantic

from opik.integrations.aisuite import _streamed_tool_calls

LOGGER = logging.getLogger(__name__)


class ChatCompletionChunksAggregated(pydantic.BaseModel):
    choices: List[Dict[str, Any]]
    model: Optional[str]
    usage: Optional[Dict[str, Any]]


class _ChoiceParts:
    def __init__(self) -> None:
        self.role = "assistant"
        self.text_chunks: List[str] = []
        self.finish_reason: Optional[str] = None
        self.tool_calls = _streamed_tool_calls.StreamedToolCalls()

    def add(self, stream_choice: Any) -> None:
        delta = stream_choice.delta
        if delta is not None:
            if delta.role:
                self.role = delta.role
            if delta.content:
                self.text_chunks.append(delta.content)
            for tool_call in delta.tool_calls or []:
                self.tool_calls.add(tool_call)
        if stream_choice.finish_reason:
            self.finish_reason = stream_choice.finish_reason

    def to_dict(self, index: int) -> Dict[str, Any]:
        message: Dict[str, Any] = {
            "role": self.role,
            "content": "".join(self.text_chunks),
        }
        if streamed_calls := self.tool_calls.to_list():
            message["tool_calls"] = streamed_calls
        choice: Dict[str, Any] = {"index": index, "message": message}
        if self.finish_reason:
            choice["finish_reason"] = self.finish_reason
        return choice


# OpenAI-format providers yield the openai SDK's chunks, the others yield
# aisuite's own ChatCompletionChunk; both have the same fields. With n > 1 each
# chunk carries deltas for several choices, told apart by index.
def aggregate(items: List[Any]) -> Optional[ChatCompletionChunksAggregated]:
    try:
        choices: Dict[int, _ChoiceParts] = {}
        model: Optional[str] = None
        usage: Optional[Dict[str, Any]] = None

        for chunk in items:
            model = model or getattr(chunk, "model", None)

            for stream_choice in chunk.choices or []:
                parts = choices.setdefault(stream_choice.index or 0, _ChoiceParts())
                parts.add(stream_choice)

            if chunk.usage is not None:
                usage = chunk.usage.model_dump(mode="json")

        return ChatCompletionChunksAggregated(
            choices=[choices[index].to_dict(index) for index in sorted(choices)]
            or [_ChoiceParts().to_dict(0)],
            model=model,
            usage=usage,
        )
    except Exception as exception:
        LOGGER.error(
            "Failed to aggregate aisuite stream content, reason: %s",
            str(exception),
            exc_info=True,
        )
        return None
