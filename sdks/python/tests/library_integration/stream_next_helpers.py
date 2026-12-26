import json
from typing import Any, Callable, Dict, List, Optional, Tuple

import opik

from ..testlib import (
    ANY,
    ANY_BUT_NONE,
    ANY_DICT,
    SpanModel,
    TraceModel,
    assert_equal,
)

WORDS = ["one ", "two ", "three"]
READS = [
    ("next", "one two three"),
    ("next_then_loop", "one two three"),
    ("next_then_close", "one "),
]


def chunk(
    model: str,
    content: str,
    finish_reason: Optional[str] = None,
    extra: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    payload: Dict[str, Any] = {
        "id": "chatcmpl-1",
        "object": "chat.completion.chunk",
        "created": 1,
        "model": model,
        "choices": [
            {
                "index": 0,
                "delta": {"role": "assistant", "content": content},
                "finish_reason": finish_reason,
            }
        ],
    }
    if extra:
        payload.update(extra)
    return payload


def sse_events(model: str, extra: Optional[Dict[str, Any]] = None) -> List[bytes]:
    events = [chunk(model, word, extra=extra) for word in WORDS[:-1]] + [
        chunk(model, WORDS[-1], "stop", extra=extra)
    ]
    return [f"data: {json.dumps(event)}\n\n".encode() for event in events] + [
        b"data: [DONE]\n\n"
    ]


def handler(
    httpx_module: Any, model: str, extra: Optional[Dict[str, Any]] = None
) -> Callable:
    def _handler(request: Any) -> Any:
        return httpx_module.Response(
            200,
            content=b"".join(sse_events(model, extra=extra)),
            headers={"content-type": "text/event-stream"},
        )

    return _handler


def stream_handler(httpx_module: Any, byte_stream: Any) -> Callable:
    return lambda request: httpx_module.Response(
        200, stream=byte_stream, headers={"content-type": "text/event-stream"}
    )


def failing_streams(
    httpx_module: Any, model: str, extra: Optional[Dict[str, Any]] = None
) -> Tuple[type, type]:
    events = sse_events(model, extra=extra)

    class FailingStream(httpx_module.SyncByteStream):
        def __iter__(self):
            yield events[0]
            raise httpx_module.ReadError("connection dropped")

    class AsyncFailingStream(httpx_module.AsyncByteStream):
        async def __aiter__(self):
            yield events[0]
            raise httpx_module.ReadError("connection dropped")

    return FailingStream, AsyncFailingStream


def create_kwargs(model: str) -> Dict[str, Any]:
    return dict(model=model, messages=[{"role": "user", "content": "hi"}], stream=True)


def assert_trace(
    fake_backend: Any,
    content: Optional[str],
    *,
    model: str,
    provider: str,
    tags: List[str],
    error_info: Any = None,
) -> None:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    expected_output = (
        None
        if error_info
        else {
            "choices": [
                {
                    "index": 0,
                    "message": {"role": "assistant", "content": content},
                    **({"finish_reason": "stop"} if content == "".join(WORDS) else {}),
                }
            ]
        }
    )
    expected_input = ANY_DICT.containing(
        {"messages": [{"role": "user", "content": "hi"}]}
    )
    assert_equal(
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat_completion_stream",
            input=expected_input,
            output=expected_output,
            tags=tags,
            metadata=ANY_DICT,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            error_info=error_info,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="chat_completion_stream",
                    input=expected_input,
                    output=expected_output,
                    tags=tags,
                    metadata=ANY_DICT,
                    usage=ANY,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                    model=model,
                    provider=provider,
                    error_info=error_info,
                )
            ],
        ),
        fake_backend.trace_trees[0],
    )


def read(stream: Any, how: str) -> List[str]:
    if how == "next":
        return [
            c.choices[0].delta.content for c in iter(lambda: next(stream, None), None)
        ]
    first = next(stream).choices[0].delta.content
    if how == "next_then_close":
        stream.close()
        return [first]
    return [first] + [c.choices[0].delta.content for c in stream]


async def aread(stream: Any, how: str) -> List[str]:
    if how == "next":
        collected = []
        while True:
            try:
                collected.append((await stream.__anext__()).choices[0].delta.content)
            except StopAsyncIteration:
                return collected
    first = (await stream.__anext__()).choices[0].delta.content
    if how == "next_then_close":
        await stream.close()
        return [first]
    return [first] + [c.choices[0].delta.content async for c in stream]
