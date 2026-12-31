from typing import Any, Dict, List, Optional, Tuple

from openai.types.chat import chat_completion_chunk


class StreamedToolCalls:
    """Reassembles the tool calls of one choice of a chat completion stream.

    Each call arrives as fragments, and ``index`` says which call a fragment
    belongs to. Some OpenAI-compatible servers (Gemini among them) omit it, or
    can send the same one for every call, so the call ``id`` is used as well. A
    new ``index`` always opens a call; at an ``index`` already in use, or with
    none, only a fragment that names a function can open another.
    """

    def __init__(self) -> None:
        # (index, call) in the order the calls were opened
        self._calls: List[Tuple[Optional[int], Dict[str, Any]]] = []

    def add(self, tool_call: chat_completion_chunk.ChoiceDeltaToolCall) -> None:
        payload = tool_call.model_dump(exclude_none=True)
        # `index` orders fragments inside the stream; a non-streamed response
        # message does not carry it, and dropping it here keeps both shapes
        # interchangeable.
        payload.pop("index", None)

        call = self._find_call(tool_call.index, payload)
        if call is None:
            self._calls.append((tool_call.index, payload))
        else:
            _merge_fragment(call, payload)

    def to_list(self) -> List[Dict[str, Any]]:
        # In index order, then the calls streamed without an index, in the order
        # they were opened.
        ordered = sorted(
            self._calls, key=lambda entry: (entry[0] is None, entry[0] or 0)
        )
        return [call for _, call in ordered]

    def _find_call(
        self, index: Optional[int], fragment: Dict[str, Any]
    ) -> Optional[Dict[str, Any]]:
        """Returns the call ``fragment`` continues, or None if it opens one."""
        call_id = fragment.get("id")
        # The call opened last at this index, or last of all without an index.
        current: Optional[Dict[str, Any]] = None
        for call_index, call in reversed(self._calls):
            if None not in (index, call_index) and index != call_index:
                continue
            if call_id and call.get("id") == call_id:
                return call
            if current is None and (index is None or call_index == index):
                current = call

        if current is None or not _function_name(fragment):
            return current
        if index is None:
            return None if _function_name(current) else current
        if call_id and current.get("id") and current["id"] != call_id:
            return None
        return current


def _function_name(call: Dict[str, Any]) -> Optional[str]:
    return (call.get("function") or {}).get("name")


def _merge_fragment(call: Dict[str, Any], fragment: Dict[str, Any]) -> None:
    for key in ("id", "type"):
        if not call.get(key) and fragment.get(key):
            call[key] = fragment[key]

    fragment_function = fragment.get("function") or {}
    function = call.setdefault("function", {})
    if not function.get("name") and fragment_function.get("name"):
        function["name"] = fragment_function["name"]
    if fragment_function.get("arguments"):
        function["arguments"] = (function.get("arguments") or "") + fragment_function[
            "arguments"
        ]
