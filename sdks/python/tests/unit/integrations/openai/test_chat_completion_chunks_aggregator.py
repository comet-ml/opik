import json
from typing import Any, Dict, List, Optional, Tuple

import pytest
from openai.types.chat import (
    ChatCompletionChunk,
    ChatCompletionMessage,
    chat_completion_chunk,
)

from opik.integrations.openai import chat_completion_chunks_aggregator

CREATED = 1750000000
CHUNK_ID = "chatcmpl-1"
MODEL = "gpt-4o-mini"

WEATHER_ARGS_PART_1 = '{"location"'
WEATHER_ARGS_PART_2 = ': "Paris"}'
WEATHER_ARGS = WEATHER_ARGS_PART_1 + WEATHER_ARGS_PART_2

FIRST_ARGS = '{"a": 1}'
SECOND_ARGS_PART_1 = '{"b": '
SECOND_ARGS_PART_2 = "2}"
SECOND_ARGS = SECOND_ARGS_PART_1 + SECOND_ARGS_PART_2

CITY_ARGS = '{"city": "Paris"}'


def _delta(**fields: Any) -> chat_completion_chunk.ChoiceDelta:
    """Build a delta carrying only the keys a provider actually sends.

    ``model_construct`` leaves absent keys absent. A continuation fragment
    repeats neither ``id``/``type`` nor the function ``name``; from OpenAI it does
    always carry ``index``. Compatible servers that leave ``index`` out are
    covered with ``_compatible_tool_call_chunk``.
    """
    return chat_completion_chunk.ChoiceDelta.model_construct(**fields)


def _tool_call(
    index: int,
    *,
    call_id: Optional[str] = None,
    call_type: Optional[str] = None,
    name: Optional[str] = None,
    arguments: Optional[str] = None,
) -> chat_completion_chunk.ChoiceDeltaToolCall:
    function: Dict[str, Any] = {}
    if name is not None:
        function["name"] = name
    if arguments is not None:
        function["arguments"] = arguments

    fields: Dict[str, Any] = {"function": function, "index": index}
    if call_id is not None:
        fields["id"] = call_id
    if call_type is not None:
        fields["type"] = call_type

    return chat_completion_chunk.ChoiceDeltaToolCall.model_construct(**fields)


def _chunk(
    choices: List[Tuple[int, Optional[str], chat_completion_chunk.ChoiceDelta]],
    usage: Optional[Dict[str, Any]] = None,
    logprobs_by_choice: Optional[Dict[int, Any]] = None,
    service_tier: Any = None,
) -> ChatCompletionChunk:
    logprobs_by_choice = logprobs_by_choice or {}
    return ChatCompletionChunk.model_construct(
        id=CHUNK_ID,
        model=MODEL,
        object="chat.completion.chunk",
        created=CREATED,
        choices=[
            chat_completion_chunk.Choice.model_construct(
                index=index,
                finish_reason=finish_reason,
                logprobs=logprobs_by_choice.get(index),
                delta=delta,
            )
            for index, finish_reason, delta in choices
        ],
        service_tier=service_tier,
        system_fingerprint=None,
        usage=usage,
    )


def _token_logprob(
    token: str, logprob: float
) -> chat_completion_chunk.ChatCompletionTokenLogprob:
    return chat_completion_chunk.ChatCompletionTokenLogprob.model_validate(
        {
            "token": token,
            "bytes": list(token.encode()),
            "logprob": logprob,
            "top_logprobs": [],
        }
    )


def _logprobs(
    *,
    content: Optional[List[chat_completion_chunk.ChatCompletionTokenLogprob]] = None,
    refusal: Optional[List[chat_completion_chunk.ChatCompletionTokenLogprob]] = None,
) -> chat_completion_chunk.ChoiceLogprobs:
    return chat_completion_chunk.ChoiceLogprobs(
        content=content,
        refusal=refusal,
    )


def _tool_call_stream() -> List[ChatCompletionChunk]:
    """A streamed response that only invokes one tool, arguments split over chunks."""
    return [
        _chunk([(0, None, _delta(role="assistant"))]),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(
                                0,
                                call_id="call_9F2a",
                                call_type="function",
                                name="get_weather",
                                arguments="",
                            )
                        ]
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(tool_calls=[_tool_call(0, arguments=WEATHER_ARGS_PART_1)]),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(tool_calls=[_tool_call(0, arguments=WEATHER_ARGS_PART_2)]),
                )
            ]
        ),
        _chunk([(0, "tool_calls", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 41, "completion_tokens": 17, "total_tokens": 58},
        ),
    ]


def _message(aggregated: Any) -> Dict[str, Any]:
    return aggregated.model_dump()["choices"][0]["message"]


def test_aggregate__stream_with_one_tool_call__keeps_the_reassembled_call() -> None:
    aggregated = chat_completion_chunks_aggregator.aggregate(_tool_call_stream())

    assert aggregated is not None
    assert _message(aggregated) == {
        "role": "assistant",
        "content": "",
        "tool_calls": [
            {
                "id": "call_9F2a",
                "type": "function",
                "function": {"name": "get_weather", "arguments": WEATHER_ARGS},
            }
        ],
    }
    assert aggregated.model_dump()["choices"][0]["finish_reason"] == "tool_calls"


def test_aggregate__stream_tool_call__reports_the_non_streamed_message_shape() -> None:
    """The recorded output must be interchangeable with a non-streamed response."""
    non_streamed_message = ChatCompletionMessage.model_validate(
        {
            "role": "assistant",
            "content": None,
            "tool_calls": [
                {
                    "id": "call_9F2a",
                    "type": "function",
                    "function": {"name": "get_weather", "arguments": WEATHER_ARGS},
                }
            ],
        }
    )

    aggregated = chat_completion_chunks_aggregator.aggregate(_tool_call_stream())

    assert aggregated is not None
    assert (
        _message(aggregated)["tool_calls"]
        == json.loads(non_streamed_message.model_dump_json())["tool_calls"]
    )


def test_aggregate__stream_with_parallel_tool_calls__keeps_every_call() -> None:
    stream = [
        _chunk([(0, None, _delta(role="assistant"))]),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(
                                0,
                                call_id="call_first",
                                call_type="function",
                                name="fn_first",
                                arguments="",
                            ),
                            _tool_call(
                                1,
                                call_id="call_second",
                                call_type="function",
                                name="fn_second",
                                arguments="",
                            ),
                        ]
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(0, arguments=FIRST_ARGS),
                            _tool_call(1, arguments=SECOND_ARGS_PART_1),
                        ]
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(tool_calls=[_tool_call(1, arguments=SECOND_ARGS_PART_2)]),
                )
            ]
        ),
        _chunk([(0, "tool_calls", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert _message(aggregated)["tool_calls"] == [
        {
            "id": "call_first",
            "type": "function",
            "function": {"name": "fn_first", "arguments": FIRST_ARGS},
        },
        {
            "id": "call_second",
            "type": "function",
            "function": {"name": "fn_second", "arguments": SECOND_ARGS},
        },
    ]


def test_aggregate__stream_with_content_and_a_tool_call__keeps_both() -> None:
    stream = [
        _chunk([(0, None, _delta(role="assistant", content="Let me check"))]),
        _chunk([(0, None, _delta(content=" the weather."))]),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(
                                0,
                                call_id="call_B1",
                                call_type="function",
                                name="get_weather",
                                arguments=CITY_ARGS,
                            )
                        ]
                    ),
                )
            ]
        ),
        _chunk([(0, "tool_calls", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    message = _message(aggregated)
    assert message["content"] == "Let me check the weather."
    assert message["tool_calls"] == [
        {
            "id": "call_B1",
            "type": "function",
            "function": {"name": "get_weather", "arguments": CITY_ARGS},
        }
    ]


def test_aggregate__text_only_stream__output_unchanged() -> None:
    stream = [
        _chunk([(0, None, _delta(role="assistant", content="Hello"))]),
        _chunk([(0, None, _delta(content=" world"))]),
        _chunk([(0, "stop", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7},
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello world"},
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": None,
        "system_fingerprint": None,
        "usage": {
            "prompt_tokens": 5,
            "completion_tokens": 2,
            "total_tokens": 7,
            "completion_tokens_details": None,
            "prompt_tokens_details": None,
        },
    }


def test_aggregate__logprobs_across_chunks__keeps_content_and_refusal_tokens() -> None:
    stream = [
        _chunk(
            [(0, None, _delta(role="assistant", content="Hello"))],
            logprobs_by_choice={0: _logprobs(content=[_token_logprob("Hello", -0.1)])},
        ),
        _chunk(
            [(0, None, _delta(content=" world"))],
            logprobs_by_choice={
                0: _logprobs(
                    content=[_token_logprob(" world", -0.2)],
                    refusal=[_token_logprob("blocked", -0.3)],
                )
            },
        ),
        _chunk(
            [(0, "stop", _delta())],
            logprobs_by_choice={
                0: _logprobs(refusal=[_token_logprob(" request", -0.4)])
            },
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello world"},
                "logprobs": {
                    "content": [
                        {
                            "token": "Hello",
                            "bytes": [72, 101, 108, 108, 111],
                            "logprob": -0.1,
                            "top_logprobs": [],
                        },
                        {
                            "token": " world",
                            "bytes": [32, 119, 111, 114, 108, 100],
                            "logprob": -0.2,
                            "top_logprobs": [],
                        },
                    ],
                    "refusal": [
                        {
                            "token": "blocked",
                            "bytes": [98, 108, 111, 99, 107, 101, 100],
                            "logprob": -0.3,
                            "top_logprobs": [],
                        },
                        {
                            "token": " request",
                            "bytes": [32, 114, 101, 113, 117, 101, 115, 116],
                            "logprob": -0.4,
                            "top_logprobs": [],
                        },
                    ],
                },
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": None,
        "system_fingerprint": None,
        "usage": None,
    }


def test_aggregate__empty_logprobs_content__keeps_provider_shape() -> None:
    stream = [
        _chunk(
            [(0, None, _delta(role="assistant", content="Hello"))],
            logprobs_by_choice={0: _logprobs(content=[])},
        ),
        _chunk([(0, "stop", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello"},
                "logprobs": {"content": [], "refusal": None},
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": None,
        "system_fingerprint": None,
        "usage": None,
    }


def test_aggregate__raw_list_logprobs__skips_them_and_keeps_valid_chunks() -> None:
    stream = [
        _chunk(
            [(0, None, _delta(role="assistant", content="Hello"))],
            logprobs_by_choice={0: _logprobs(content=[_token_logprob("Hello", -0.1)])},
        ),
        _chunk(
            [(0, None, _delta(content=" world"))],
            logprobs_by_choice={0: [_token_logprob(" world", -0.2)]},
        ),
        _chunk([(0, "stop", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello world"},
                "logprobs": {
                    "content": [
                        {
                            "token": "Hello",
                            "bytes": [72, 101, 108, 108, 111],
                            "logprob": -0.1,
                            "top_logprobs": [],
                        }
                    ],
                    "refusal": None,
                },
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": None,
        "system_fingerprint": None,
        "usage": None,
    }


def test_aggregate__dict_logprobs__merges_only_list_values() -> None:
    dict_logprobs_chunk = _chunk(
        [(0, "stop", _delta(content=" world"))],
    )
    object.__setattr__(
        dict_logprobs_chunk.choices[0],
        "logprobs",
        {
            "content": [_token_logprob(" world", -0.2).model_dump()],
            "refusal": "not-a-list",
        },
    )
    stream = [
        _chunk(
            [(0, None, _delta(role="assistant", content="Hello"))],
            logprobs_by_choice={0: _logprobs(content=[_token_logprob("Hello", -0.1)])},
        ),
        dict_logprobs_chunk,
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hello world"},
                "logprobs": {
                    "content": [
                        {
                            "token": "Hello",
                            "bytes": [72, 101, 108, 108, 111],
                            "logprob": -0.1,
                            "top_logprobs": [],
                        },
                        {
                            "token": " world",
                            "bytes": [32, 119, 111, 114, 108, 100],
                            "logprob": -0.2,
                            "top_logprobs": [],
                        },
                    ],
                    "refusal": None,
                },
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": None,
        "system_fingerprint": None,
        "usage": None,
    }


def test_aggregate__two_interleaved_choices__keeps_logprobs_independent() -> None:
    stream = [
        _chunk(
            [(1, None, _delta(role="assistant", content="Second"))],
            logprobs_by_choice={1: _logprobs(content=[_token_logprob("Second", -0.2)])},
        ),
        _chunk(
            [(0, None, _delta(role="assistant", content="First"))],
            logprobs_by_choice={0: _logprobs(content=[_token_logprob("First", -0.1)])},
        ),
        _chunk([(1, None, _delta(content=" choice"))]),
        _chunk(
            [(0, "stop", _delta(content=" choice"))],
            logprobs_by_choice={
                0: _logprobs(content=[_token_logprob(" choice", -0.3)])
            },
        ),
        _chunk([(1, "length", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 3, "completion_tokens": 4, "total_tokens": 7},
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump()["choices"] == [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "First choice"},
            "logprobs": {
                "content": [
                    {
                        "token": "First",
                        "bytes": [70, 105, 114, 115, 116],
                        "logprob": -0.1,
                        "top_logprobs": [],
                    },
                    {
                        "token": " choice",
                        "bytes": [32, 99, 104, 111, 105, 99, 101],
                        "logprob": -0.3,
                        "top_logprobs": [],
                    },
                ],
                "refusal": None,
            },
            "finish_reason": "stop",
        },
        {
            "index": 1,
            "message": {"role": "assistant", "content": "Second choice"},
            "logprobs": {
                "content": [
                    {
                        "token": "Second",
                        "bytes": [83, 101, 99, 111, 110, 100],
                        "logprob": -0.2,
                        "top_logprobs": [],
                    }
                ],
                "refusal": None,
            },
            "finish_reason": "length",
        },
    ]
    assert aggregated.model_dump()["usage"] == {
        "prompt_tokens": 3,
        "completion_tokens": 4,
        "total_tokens": 7,
        "completion_tokens_details": None,
        "prompt_tokens_details": None,
    }


@pytest.mark.parametrize(
    ("service_tiers", "expected_service_tier"),
    [
        pytest.param([None, "priority", "default"], "priority", id="present"),
        pytest.param([None, None, None], None, id="absent"),
        pytest.param([1, None, None], None, id="non-string"),
        pytest.param(["", "default", None], "default", id="empty-then-present"),
    ],
)
def test_aggregate__service_tier__keeps_first_value_or_none(
    service_tiers: List[Any], expected_service_tier: Optional[str]
) -> None:
    stream = [
        _chunk(
            [(0, None, _delta(role="assistant", content="Hi"))],
            service_tier=service_tiers[0],
        ),
        _chunk(
            [(0, "stop", _delta())],
            service_tier=service_tiers[1],
        ),
        _chunk([], service_tier=service_tiers[2]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump() == {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "Hi"},
                "finish_reason": "stop",
            }
        ],
        "created": CREATED,
        "id": CHUNK_ID,
        "model": MODEL,
        "object": "chat.completion",
        "service_tier": expected_service_tier,
        "system_fingerprint": None,
        "usage": None,
    }


def test_aggregate__usage_only_final_chunk__keeps_usage_and_adds_no_tool_calls_key() -> (
    None
):
    stream = [
        _chunk([(0, None, _delta(role="assistant", content="Hi"))]),
        _chunk([(0, "stop", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 3, "completion_tokens": 1, "total_tokens": 4},
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert "tool_calls" not in _message(aggregated)
    assert aggregated.model_dump()["usage"]["total_tokens"] == 4


def test_aggregate__fragment_with_explicit_nulls__reports_no_null_values() -> None:
    """Some gateways send `"id": null` instead of leaving the key out."""
    null_fragment = chat_completion_chunk.ChoiceDeltaToolCall.model_construct(
        index=0,
        id=None,
        type=None,
        function=chat_completion_chunk.ChoiceDeltaToolCallFunction(
            name=None, arguments=CITY_ARGS
        ),
    )
    stream = [
        _chunk([(0, None, _delta(tool_calls=[null_fragment]))]),
        _chunk([(0, "stop", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert _message(aggregated)["tool_calls"] == [
        {"function": {"arguments": CITY_ARGS}}
    ]


def test_aggregate__chunks_parsed_from_sse_payloads__reassembles_the_call() -> None:
    """`model_validate_json` is how the client turns `data:` lines into chunks."""

    def payload(
        delta: Dict[str, Any],
        finish_reason: Optional[str] = None,
        usage: Optional[Dict[str, Any]] = None,
    ) -> str:
        body: Dict[str, Any] = {
            "id": CHUNK_ID,
            "object": "chat.completion.chunk",
            "created": CREATED,
            "model": MODEL,
            "choices": [
                {
                    "index": 0,
                    "delta": delta,
                    "logprobs": None,
                    "finish_reason": finish_reason,
                }
            ],
        }
        if usage is not None:
            body["choices"] = []
            body["usage"] = usage
        return json.dumps(body)

    stream = [
        ChatCompletionChunk.model_validate_json(
            payload({"role": "assistant", "content": None})
        ),
        ChatCompletionChunk.model_validate_json(
            payload(
                {
                    "tool_calls": [
                        {
                            "index": 0,
                            "id": "call_sse",
                            "type": "function",
                            "function": {"name": "get_weather", "arguments": ""},
                        }
                    ]
                }
            )
        ),
        ChatCompletionChunk.model_validate_json(
            payload(
                {"tool_calls": [{"index": 0, "function": {"arguments": CITY_ARGS}}]},
                finish_reason="tool_calls",
            )
        ),
        ChatCompletionChunk.model_validate_json(
            payload(
                {},
                usage={
                    "prompt_tokens": 41,
                    "completion_tokens": 17,
                    "total_tokens": 58,
                },
            )
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert _message(aggregated)["tool_calls"] == [
        {
            "id": "call_sse",
            "type": "function",
            "function": {"name": "get_weather", "arguments": CITY_ARGS},
        }
    ]
    assert aggregated.model_dump()["usage"]["total_tokens"] == 58


def test_aggregate__fragments_arrive_out_of_index_order__ordered_by_index() -> None:
    """`index` decides both identity and order, not the order chunks arrive in."""
    stream = [
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(
                                1,
                                call_id="call_b",
                                name="second_fn",
                                arguments='{"b": ',
                            ),
                            _tool_call(
                                0,
                                call_id="call_a",
                                name="first_fn",
                                arguments='{"a":',
                            ),
                        ]
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(1, arguments="2}"),
                            _tool_call(0, arguments="1}"),
                        ]
                    ),
                )
            ]
        ),
        _chunk([(0, "tool_calls", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert _message(aggregated)["tool_calls"] == [
        {
            "id": "call_a",
            "function": {"name": "first_fn", "arguments": '{"a":1}'},
        },
        {
            "id": "call_b",
            "function": {"name": "second_fn", "arguments": '{"b": 2}'},
        },
    ]


def test_aggregate__call_id_arrives_after_its_arguments__still_reported() -> None:
    stream = [
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(0, name="get_weather", arguments=CITY_ARGS)
                        ]
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        tool_calls=[
                            _tool_call(0, call_id="call_late", call_type="function")
                        ]
                    ),
                )
            ]
        ),
        _chunk([(0, "stop", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert _message(aggregated)["tool_calls"] == [
        {
            "function": {"name": "get_weather", "arguments": CITY_ARGS},
            "id": "call_late",
            "type": "function",
        }
    ]


def _compatible_tool_call_chunk(*tool_calls: Dict[str, Any]) -> ChatCompletionChunk:
    """Build a chunk as the client does from the wire, without validating it.

    ``model_validate`` would reject a tool call without ``index``; the streaming
    client accepts it and reads ``index`` as None.
    """
    return ChatCompletionChunk.model_construct(
        id=CHUNK_ID,
        object="chat.completion.chunk",
        created=CREATED,
        model=MODEL,
        choices=[
            {
                "index": 0,
                "delta": {"tool_calls": list(tool_calls)},
                "finish_reason": None,
            }
        ],
    )


def _fragment(
    arguments: str, *, name: Optional[str] = None, **fields: Any
) -> Dict[str, Any]:
    """A tool call fragment; ``id`` and ``index`` are sent only when passed."""
    function = {"arguments": arguments}
    if name is not None:
        function["name"] = name
    return {**fields, "function": function}


def _names_and_arguments(
    stream: List[ChatCompletionChunk],
) -> List[Tuple[str, str]]:
    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    return [
        (call["function"]["name"], call["function"]["arguments"])
        for call in _message(aggregated)["tool_calls"]
    ]


@pytest.mark.parametrize(
    "index_field",
    [{}, {"index": None}, {"index": 0}],
    ids=["index_omitted", "index_null", "index_always_zero"],
)
@pytest.mark.parametrize("calls_per_chunk", [1, 2])
def test_aggregate__parallel_tool_calls_without_distinct_index__keeps_every_call(
    index_field: Dict[str, Any], calls_per_chunk: int
) -> None:
    calls = [
        _fragment(FIRST_ARGS, name="first_fn", id="call_a", **index_field),
        _fragment(SECOND_ARGS, name="second_fn", id="call_b", **index_field),
    ]
    stream = [
        _compatible_tool_call_chunk(*calls[start : start + calls_per_chunk])
        for start in range(0, len(calls), calls_per_chunk)
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("second_fn", SECOND_ARGS),
    ]


@pytest.mark.parametrize(
    "index_field",
    [{}, {"index": 0}],
    ids=["index_omitted", "index_always_zero"],
)
def test_aggregate__arguments_split_without_distinct_index__join_the_call_opened_last(
    index_field: Dict[str, Any],
) -> None:
    stream = [
        _compatible_tool_call_chunk(
            _fragment("", name="first_fn", id="call_a", **index_field)
        ),
        _compatible_tool_call_chunk(_fragment(FIRST_ARGS, **index_field)),
        _compatible_tool_call_chunk(
            _fragment("", name="second_fn", id="call_b", **index_field)
        ),
        _compatible_tool_call_chunk(_fragment(SECOND_ARGS_PART_1, **index_field)),
        _compatible_tool_call_chunk(_fragment(SECOND_ARGS_PART_2, **index_field)),
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("second_fn", SECOND_ARGS),
    ]


@pytest.mark.parametrize(
    "index_field",
    [{}, {"index": 0}],
    ids=["index_omitted", "index_always_zero"],
)
def test_aggregate__fragment_repeats_an_earlier_call_id__joins_that_call(
    index_field: Dict[str, Any],
) -> None:
    stream = [
        _compatible_tool_call_chunk(
            _fragment('{"a":', name="first_fn", id="call_a", **index_field)
        ),
        _compatible_tool_call_chunk(
            _fragment(SECOND_ARGS, name="second_fn", id="call_b", **index_field)
        ),
        _compatible_tool_call_chunk(_fragment(" 1}", id="call_a", **index_field)),
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("second_fn", SECOND_ARGS),
    ]


@pytest.mark.parametrize("id_field", [{}, {"id": ""}], ids=["id_omitted", "id_empty"])
def test_aggregate__parallel_tool_calls_without_index_or_id__keeps_every_call(
    id_field: Dict[str, Any],
) -> None:
    stream = [
        _compatible_tool_call_chunk(_fragment(FIRST_ARGS, name="first_fn", **id_field)),
        _compatible_tool_call_chunk(
            _fragment(SECOND_ARGS, name="first_fn", **id_field)
        ),
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("first_fn", SECOND_ARGS),
    ]


@pytest.mark.parametrize(
    "index_field",
    [{}, {"index": 0}],
    ids=["index_omitted", "index_always_zero"],
)
def test_aggregate__new_id_on_a_fragment_without_a_name__stays_in_the_same_call(
    index_field: Dict[str, Any],
) -> None:
    stream = [
        _compatible_tool_call_chunk(
            _fragment("", name="second_fn", id="call_a", **index_field)
        ),
        _compatible_tool_call_chunk(
            _fragment(SECOND_ARGS_PART_1, id="call_b", **index_field)
        ),
        _compatible_tool_call_chunk(
            _fragment(SECOND_ARGS_PART_2, id="call_c", **index_field)
        ),
    ]

    assert _names_and_arguments(stream) == [("second_fn", SECOND_ARGS)]


def test_aggregate__interleaved_fragments_with_index_0_and_1__keeps_each_call() -> None:
    stream = [
        _compatible_tool_call_chunk(
            _fragment("", name="first_fn", id="call_a", index=0),
            _fragment("", name="second_fn", id="call_b", index=1),
        ),
        _compatible_tool_call_chunk(_fragment(SECOND_ARGS_PART_1, index=1)),
        _compatible_tool_call_chunk(_fragment(FIRST_ARGS, index=0)),
        _compatible_tool_call_chunk(_fragment(SECOND_ARGS_PART_2, index=1)),
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("second_fn", SECOND_ARGS),
    ]


def test_aggregate__same_call_id_at_two_indexes__keeps_two_calls() -> None:
    stream = [
        _compatible_tool_call_chunk(
            _fragment(FIRST_ARGS, name="first_fn", id="call_a", index=0),
            _fragment(SECOND_ARGS, name="second_fn", id="call_a", index=1),
        )
    ]

    assert _names_and_arguments(stream) == [
        ("first_fn", FIRST_ARGS),
        ("second_fn", SECOND_ARGS),
    ]


def test_aggregate__calls_with_and_without_index__keeps_all_and_orders_indexed_first() -> (
    None
):
    stream = [
        _compatible_tool_call_chunk(
            _fragment(FIRST_ARGS, name="unindexed_fn", id="call_a")
        ),
        _compatible_tool_call_chunk(
            _fragment(SECOND_ARGS, name="indexed_fn", id="call_b", index=1)
        ),
    ]

    assert _names_and_arguments(stream) == [
        ("indexed_fn", SECOND_ARGS),
        ("unindexed_fn", FIRST_ARGS),
    ]


def test_aggregate__azure_filter_chunk_first__keeps_model_id_and_created() -> None:
    """Azure OpenAI opens a stream with a prompt-annotation chunk: empty id and
    model, created 0, no choices."""
    azure_filter_chunk = ChatCompletionChunk.model_construct(
        id="",
        model="",
        object="",
        created=0,
        choices=[],
        system_fingerprint=None,
        usage=None,
    )
    stream = [
        azure_filter_chunk,
        _chunk([(0, None, _delta(role="assistant", content="Hello"))]),
        _chunk([(0, "stop", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 5, "completion_tokens": 1, "total_tokens": 6},
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    dumped = aggregated.model_dump()
    assert dumped["model"] == MODEL
    assert dumped["id"] == CHUNK_ID
    assert dumped["created"] == CREATED
    assert _message(aggregated) == {"role": "assistant", "content": "Hello"}
    assert dumped["usage"]["total_tokens"] == 6


def test_aggregate__metadata_split_across_chunks__first_non_empty_kept() -> None:
    def metadata_chunk(**fields: Any) -> ChatCompletionChunk:
        values: Dict[str, Any] = {
            "id": "",
            "model": "",
            "object": "chat.completion.chunk",
            "created": 0,
            "choices": [],
            "system_fingerprint": None,
            "usage": None,
        }
        values.update(fields)
        return ChatCompletionChunk.model_construct(**values)

    stream = [
        metadata_chunk(model=MODEL),
        metadata_chunk(id=CHUNK_ID, created=CREATED),
        metadata_chunk(
            id="chatcmpl-later",
            model="later-model",
            created=CREATED + 1,
            system_fingerprint="fp_first",
        ),
        metadata_chunk(system_fingerprint="fp_later"),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    dumped = aggregated.model_dump()
    assert dumped["model"] == MODEL
    assert dumped["id"] == CHUNK_ID
    assert dumped["created"] == CREATED
    assert dumped["system_fingerprint"] == "fp_first"


def test_aggregate__stream_with_two_choices__keeps_each_choice_apart() -> None:
    """With `n=2` each chunk carries one choice's delta, named by its index."""
    stream = [
        _chunk([(0, None, _delta(role="assistant", content=""))]),
        _chunk([(1, None, _delta(role="assistant", content=""))]),
        _chunk([(0, None, _delta(content="Hello"))]),
        _chunk([(1, None, _delta(content="Hi"))]),
        _chunk([(0, None, _delta(content=" world"))]),
        _chunk([(1, None, _delta(content=" there"))]),
        _chunk([(0, "stop", _delta())]),
        _chunk([(1, "length", _delta())]),
        _chunk(
            [],
            usage={"prompt_tokens": 3, "completion_tokens": 4, "total_tokens": 7},
        ),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    assert aggregated.model_dump()["choices"] == [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "Hello world"},
            "finish_reason": "stop",
        },
        {
            "index": 1,
            "message": {"role": "assistant", "content": "Hi there"},
            "finish_reason": "length",
        },
    ]


def test_aggregate__two_choices_with_tool_calls__each_keeps_its_own_call() -> None:
    """Tool call index 0 of choice 1 is a different call from index 0 of choice 0."""
    stream = [
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(
                        role="assistant",
                        tool_calls=[
                            _tool_call(
                                0,
                                call_id="call_c0",
                                call_type="function",
                                name="get_weather",
                                arguments=WEATHER_ARGS_PART_1,
                            )
                        ],
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    1,
                    None,
                    _delta(
                        role="assistant",
                        tool_calls=[
                            _tool_call(
                                0,
                                call_id="call_c1",
                                call_type="function",
                                name="get_weather",
                                arguments=CITY_ARGS,
                            )
                        ],
                    ),
                )
            ]
        ),
        _chunk(
            [
                (
                    0,
                    None,
                    _delta(tool_calls=[_tool_call(0, arguments=WEATHER_ARGS_PART_2)]),
                )
            ]
        ),
        _chunk([(0, "tool_calls", _delta())]),
        _chunk([(1, "tool_calls", _delta())]),
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(stream)

    assert aggregated is not None
    choices = aggregated.model_dump()["choices"]
    assert [choice["message"]["tool_calls"] for choice in choices] == [
        [
            {
                "id": "call_c0",
                "type": "function",
                "function": {"name": "get_weather", "arguments": WEATHER_ARGS},
            }
        ],
        [
            {
                "id": "call_c1",
                "type": "function",
                "function": {"name": "get_weather", "arguments": CITY_ARGS},
            }
        ],
    ]


def _compatible_chunk(
    delta: Dict[str, Any], finish_reason: Optional[str] = None
) -> ChatCompletionChunk:
    """Parse a chunk the way the SDK does, keeping fields it does not declare."""
    return ChatCompletionChunk.model_validate(
        {
            "id": CHUNK_ID,
            "object": "chat.completion.chunk",
            "created": CREATED,
            "model": MODEL,
            "choices": [{"index": 0, "delta": delta, "finish_reason": finish_reason}],
        }
    )


def test_aggregate__compatible_stream_with_reasoning_content__keeps_the_reasoning() -> (
    None
):
    chunks = [
        _compatible_chunk({"role": "assistant", "reasoning_content": "2 + 2"}),
        _compatible_chunk({"reasoning_content": " is 4."}),
        _compatible_chunk({"content": "4"}),
        _compatible_chunk({}, finish_reason="stop"),
    ]

    message = _message(chat_completion_chunks_aggregator.aggregate(chunks))

    non_streamed_message = ChatCompletionMessage.model_validate(
        {"role": "assistant", "content": "4", "reasoning_content": "2 + 2 is 4."}
    ).model_dump(exclude_none=True)
    assert message == non_streamed_message


def test_aggregate__compatible_stream_with_reasoning__keeps_the_reasoning() -> None:
    chunks = [
        _compatible_chunk({"role": "assistant", "reasoning": "Think"}),
        _compatible_chunk({"reasoning": "ing."}),
        _compatible_chunk({"content": "Done"}),
        _compatible_chunk({}, finish_reason="stop"),
    ]

    message = _message(chat_completion_chunks_aggregator.aggregate(chunks))

    assert message["reasoning"] == "Thinking."
    assert message["content"] == "Done"


def test_aggregate__two_choices_with_reasoning__each_keeps_its_own_reasoning() -> None:
    chunks = [
        ChatCompletionChunk.model_validate(
            {
                "id": CHUNK_ID,
                "object": "chat.completion.chunk",
                "created": CREATED,
                "model": MODEL,
                "choices": [{"index": index, "delta": delta, "finish_reason": None}],
            }
        )
        for index, delta in [
            (0, {"role": "assistant", "reasoning_content": "First "}),
            (1, {"role": "assistant", "reasoning_content": "Second "}),
            (0, {"reasoning_content": "thought.", "content": "A"}),
            (1, {"reasoning_content": "thought.", "content": "B"}),
        ]
    ]

    aggregated = chat_completion_chunks_aggregator.aggregate(chunks)

    assert aggregated is not None
    messages = [choice["message"] for choice in aggregated.choices]
    assert [m["reasoning_content"] for m in messages] == [
        "First thought.",
        "Second thought.",
    ]
    assert [m["content"] for m in messages] == ["A", "B"]
