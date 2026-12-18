import json
from typing import Any, Dict, List, Optional, Tuple

import pytest

from opik.integrations.bedrock.invoke_model import chunks_aggregator
from opik.integrations.bedrock.invoke_model.chunks_aggregator import format_detector

USAGE = {"usage": {"prompt_tokens": 8, "completion_tokens": 5}}
METRICS = {
    "amazon-bedrock-invocationMetrics": {"inputTokenCount": 9, "outputTokenCount": 6}
}


def _chunk(choices: List[Any], **extra: Any) -> Dict[str, Any]:
    payload = {"object": "chat.completion.chunk", "choices": choices, **extra}
    return {"chunk": {"bytes": json.dumps(payload).encode()}}


def _delta(text: str) -> Dict[str, Any]:
    return _chunk([{"delta": {"content": text}, "finish_reason": None}])


STOP = _chunk([{"delta": {}, "finish_reason": "stop"}])


@pytest.mark.parametrize(
    "last_chunks, finish_reason, tokens",
    [
        # End of a us.openai.gpt-6-sol stream: finish_reason, then usage and
        # metrics with empty choices. The metrics win over usage.
        ([STOP, _chunk([], **USAGE, **METRICS)], "stop", (9, 6)),
        ([_chunk([{"delta": {}, "finish_reason": "stop"}], **USAGE)], "stop", (8, 5)),
        # A malformed choice or delta keeps the rest of its chunk
        ([STOP, _chunk(["oops"], **USAGE, **METRICS)], "stop", (9, 6)),
        (
            [_chunk([{"delta": "oops", "finish_reason": "stop"}], **USAGE)],
            "stop",
            (8, 5),
        ),
        # A JSON true is not a count, although bool is an int in Python
        (
            [STOP, _chunk([], usage={"prompt_tokens": True, "completion_tokens": 5})],
            "stop",
            (0, 5),
        ),
        # Cut before finish_reason: still reported under finish_reason, as null
        ([], None, (0, 0)),
    ],
    ids=[
        "metrics-win",
        "usage",
        "scalar-choice",
        "scalar-delta",
        "bool-count",
        "no-finish-reason",
    ],
)
def test_aggregate_chunks__openai_chunks__text_finish_reason_and_tokens_kept(
    last_chunks: List[Dict[str, Any]],
    finish_reason: Optional[str],
    tokens: Tuple[int, int],
) -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [_delta("po"), _delta("ng"), *last_chunks]
    )

    choice = response.native_response["choices"][0]
    assert choice["message"]["content"] == "pong"
    assert choice["finish_reason"] == finish_reason
    assert "stop_reason" not in choice
    assert response.usage == {
        "inputTokens": tokens[0],
        "outputTokens": tokens[1],
        "totalTokens": sum(tokens),
    }


@pytest.mark.parametrize(
    "choices, expected_format",
    [
        ([{"delta": {"content": "po"}}], "openai"),
        ([{"message": {"content": "po"}}], "mistral"),
        # A string choice is neither; a key test on it would be a substring test
        (["delta"], "claude"),
        (["message"], "claude"),
    ],
)
def test_detect_format__chat_completion_chunk__routed_by_choice_shape(
    choices: List[Any], expected_format: str
) -> None:
    assert format_detector.detect_format([_chunk(choices)]) == expected_format


def test_aggregate_chunks__two_fragments_for_one_tool_call__arguments_concatenated() -> (
    None
):
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "call_weather",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city":',
                                    },
                                }
                            ]
                        },
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "function": {"arguments": '"Paris"}'},
                                }
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ],
                **USAGE,
            ),
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                        {
                            "id": "call_weather",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city":"Paris"}',
                            },
                        }
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
    }
    assert response.usage == {"inputTokens": 8, "outputTokens": 5, "totalTokens": 13}


def test_aggregate_chunks__null_tool_call_fields__arguments_concatenated() -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "call_weather",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city":',
                                    },
                                }
                            ]
                        },
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": None,
                                    "type": None,
                                    "function": {
                                        "name": None,
                                        "arguments": '"Paris"}',
                                    },
                                }
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            ),
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                        {
                            "id": "call_weather",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city":"Paris"}',
                            },
                        }
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
    }
    assert response.usage == {"inputTokens": 0, "outputTokens": 0, "totalTokens": 0}


def test_aggregate_chunks__empty_tool_call_identity_fields__first_values_kept() -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "call_weather",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city":',
                                    },
                                }
                            ]
                        },
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "",
                                    "function": {
                                        "name": "",
                                        "arguments": '"Paris"}',
                                    },
                                }
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            ),
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                        {
                            "id": "call_weather",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city":"Paris"}',
                            },
                        }
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
    }
    assert response.usage == {"inputTokens": 0, "outputTokens": 0, "totalTokens": 0}


def test_aggregate_chunks__interleaved_parallel_tool_calls__ordered_by_index() -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 1,
                                    "id": "call_time",
                                    "type": "function",
                                    "function": {
                                        "name": "get_time",
                                        "arguments": '{"city":',
                                    },
                                }
                            ]
                        },
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 0,
                                    "id": "call_weather",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city":',
                                    },
                                }
                            ]
                        },
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": 1,
                                    "function": {"arguments": '"Tokyo"}'},
                                },
                                {
                                    "index": 0,
                                    "function": {"arguments": '"Paris"}'},
                                },
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            ),
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                        {
                            "id": "call_weather",
                            "type": "function",
                            "function": {
                                "name": "get_weather",
                                "arguments": '{"city":"Paris"}',
                            },
                        },
                        {
                            "id": "call_time",
                            "type": "function",
                            "function": {
                                "name": "get_time",
                                "arguments": '{"city":"Tokyo"}',
                            },
                        },
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
    }
    assert response.usage == {"inputTokens": 0, "outputTokens": 0, "totalTokens": 0}


def test_aggregate_chunks__malformed_tool_call_fragments__skipped_without_raising() -> (
    None
):
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {"tool_calls": "not-a-list"},
                        "finish_reason": None,
                    }
                ]
            ),
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                "not-a-dict",
                                {"function": {"arguments": "missing index"}},
                                {
                                    "index": "0",
                                    "function": {"arguments": "non-int index"},
                                },
                                {"index": 0, "function": "not-a-dict"},
                                {"index": 0, "id": 1},
                                {"index": 0, "function": {"name": 1}},
                                {
                                    "index": 0,
                                    "id": "call_partial",
                                    "function": {
                                        "name": "partially_valid_tool",
                                        "arguments": {},
                                    },
                                },
                                {
                                    "index": 0,
                                    "type": "function",
                                    "function": {
                                        "arguments": "{}",
                                    },
                                },
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            ),
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                        {
                            "id": "call_partial",
                            "type": "function",
                            "function": {
                                "name": "partially_valid_tool",
                                "arguments": "{}",
                            },
                        }
                    ],
                },
                "finish_reason": "tool_calls",
            }
        ],
    }
    assert response.usage == {"inputTokens": 0, "outputTokens": 0, "totalTokens": 0}


def test_aggregate_chunks__negative_tool_call_index__fragment_skipped() -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {
                            "tool_calls": [
                                {
                                    "index": -1,
                                    "id": "call_weather",
                                    "type": "function",
                                    "function": {
                                        "name": "get_weather",
                                        "arguments": '{"city":"Paris"}',
                                    },
                                }
                            ]
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            )
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": ""},
                "finish_reason": "tool_calls",
            }
        ],
    }


def test_aggregate_chunks__fieldless_tool_call_fragment__entry_not_created() -> None:
    response = chunks_aggregator.aggregate_chunks_to_dataclass(
        [
            _chunk(
                [
                    {
                        "delta": {"tool_calls": [{"index": 0}]},
                        "finish_reason": "tool_calls",
                    }
                ]
            )
        ]
    )

    assert response.native_response == {
        "id": None,
        "object": "chat.completion",
        "model": None,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": ""},
                "finish_reason": "tool_calls",
            }
        ],
    }
