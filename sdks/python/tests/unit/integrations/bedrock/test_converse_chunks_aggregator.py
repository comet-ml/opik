import logging
from typing import Any, Dict, List, Optional

import pytest

import opik
from opik.integrations.bedrock import track_bedrock
from opik.integrations.bedrock.converse import chunks_aggregator

from ....testlib import ANY_BUT_NONE, SpanModel, TraceModel, assert_equal

# Tool input fragments as us.openai.gpt-6-sol streams them.
PARIS = ['{"', "city", '":"', "Paris", '"}']
TOKYO = ['{"', "city", '":"', "Tokyo", '"}']


def _block(
    deltas: List[Dict[str, Any]],
    index: Optional[int],
    start: Optional[Dict[str, Any]] = None,
) -> List[Dict[str, Any]]:
    at = {} if index is None else {"contentBlockIndex": index}
    events = [{"contentBlockStart": {"start": start, **at}}] if start else []
    events += [{"contentBlockDelta": {"delta": delta, **at}} for delta in deltas]
    return events + [{"contentBlockStop": at}]


def _call(
    tool_use_id: str, fragments: List[str], index: Optional[int] = 0
) -> List[Dict[str, Any]]:
    start = {"toolUse": {"toolUseId": tool_use_id, "name": "get_weather"}}
    return _block([{"toolUse": {"input": f}} for f in fragments], index, start)


def _tool_use(tool_use_id: str, tool_input: Any) -> Dict[str, Any]:
    return {
        "toolUse": {
            "toolUseId": tool_use_id,
            "name": "get_weather",
            "input": tool_input,
        }
    }


PARIS_CALL = _tool_use("call_1", {"city": "Paris"})
TOKYO_CALL = _tool_use("call_2", {"city": "Tokyo"})


@pytest.mark.parametrize(
    "events, expected_content",
    [
        (_call("call_1", PARIS), [PARIS_CALL]),
        (
            _call("call_1", PARIS) + _call("call_2", TOKYO, index=1),
            [PARIS_CALL, TOKYO_CALL],
        ),
        (
            _block([{"text": "Let me "}, {"text": "check."}], 0)
            + _call("call_1", PARIS, index=1),
            [{"text": "Let me check."}, PARIS_CALL],
        ),
        (
            _call("call_2", TOKYO, index=1) + _call("call_1", PARIS),
            [PARIS_CALL, TOKYO_CALL],
        ),
        (
            _call("call_1", PARIS, index=None) + _call("call_2", TOKYO, index=None),
            [PARIS_CALL, TOKYO_CALL],
        ),
        (_call("call_1", [""]), [_tool_use("call_1", {})]),
        (_call("call_1", ['{"city":"Pa']), [_tool_use("call_1", '{"city":"Pa')]),
        (_block([{"text": "po"}, {"text": "ng"}], 0), [{"text": "pong"}]),
        (
            _block(
                [
                    {"reasoningContent": {"text": "2 + 2 "}},
                    {"reasoningContent": {"text": "is 4."}},
                    {"reasoningContent": {"signature": "sig-1"}},
                ],
                0,
            )
            + _block([{"text": "4"}], 1),
            [
                {
                    "reasoningContent": {
                        "reasoningText": {"text": "2 + 2 is 4.", "signature": "sig-1"}
                    }
                },
                {"text": "4"},
            ],
        ),
        (
            _block(
                [
                    {"reasoningContent": {"redactedContent": b"\x01\x02"}},
                    {"reasoningContent": {"redactedContent": b"\x03"}},
                ],
                0,
            )
            + _block([{"text": "4"}], 1),
            [
                {"reasoningContent": {"redactedContent": b"\x01\x02\x03"}},
                {"text": "4"},
            ],
        ),
        (
            _block(
                [
                    {"reasoningContent": {"redactedContent": "AQI="}},
                    {"reasoningContent": {"redactedContent": "Aw=="}},
                ],
                0,
            )
            + _block([{"text": "4"}], 1),
            [
                {"reasoningContent": {"redactedContent": "AQI=Aw=="}},
                {"text": "4"},
            ],
        ),
    ],
    ids=[
        "one-call",
        "parallel-calls",
        "text-then-call",
        "blocks-out-of-order",
        "no-content-block-index",
        "no-arguments",
        "cut-off-input",
        "text-only",
        "reasoning-then-text",
        "redacted-reasoning-then-text",
        "redacted-reasoning-base64-string-then-text",
    ],
)
def test_aggregate_converse_stream_chunks__content_blocks__converse_layout(
    events, expected_content
):
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [{"messageStart": {"role": "assistant"}}, *events]
    )

    assert result["output"]["message"]["content"] == expected_content


def test_aggregate_converse_stream_chunks__cut_off_tool_input__logs_block_not_input(
    caplog,
):
    caplog.set_level(logging.DEBUG, logger=chunks_aggregator.LOGGER.name)

    result = chunks_aggregator.aggregate_converse_stream_chunks(
        _call("call_1", ['{"city":"Pa'], index=2)
    )

    [block] = result["output"]["message"]["content"]
    assert block["toolUse"]["input"] == '{"city":"Pa'
    assert "content block 2" in caplog.text
    assert '{"city":"Pa' not in caplog.text


def test_aggregate_converse_stream_chunks__optional_response_fields_present__copies_all_fields():
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [
            {"messageStart": {"role": "assistant"}},
            {
                "contentBlockDelta": {
                    "contentBlockIndex": 0,
                    "delta": {"text": "Hello"},
                }
            },
            {
                "messageStop": {
                    "stopReason": "end_turn",
                    "additionalModelResponseFields": {"model": {"value": "detail"}},
                }
            },
            {
                "metadata": {
                    "usage": {"inputTokens": 10, "outputTokens": 2},
                    "metrics": {"latencyMs": 125},
                    "trace": {"guardrail": {"action": "NONE"}},
                    "serviceTier": {"type": "priority"},
                    "performanceConfig": {"latency": "optimized"},
                }
            },
        ]
    )

    assert result == {
        "output": {"message": {"role": "assistant", "content": [{"text": "Hello"}]}},
        "stopReason": "end_turn",
        "additionalModelResponseFields": {"model": {"value": "detail"}},
        "usage": {"inputTokens": 10, "outputTokens": 2},
        "metrics": {"latencyMs": 125},
        "trace": {"guardrail": {"action": "NONE"}},
        "serviceTier": {"type": "priority"},
        "performanceConfig": {"latency": "optimized"},
    }


def test_aggregate_converse_stream_chunks__empty_additional_model_response_fields__copies_field():
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [{"messageStop": {"additionalModelResponseFields": {}}}]
    )

    assert result["additionalModelResponseFields"] == {}


def test_aggregate_converse_stream_chunks__optional_response_fields_absent__keeps_legacy_output():
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [
            {"messageStop": {"stopReason": "end_turn"}},
            {
                "metadata": {
                    "usage": {"inputTokens": 10, "outputTokens": 2},
                    "metrics": {"latencyMs": 125},
                }
            },
        ]
    )

    assert result == {
        "output": {"message": {"role": "assistant", "content": [{"text": ""}]}},
        "stopReason": "end_turn",
        "usage": {"inputTokens": 10, "outputTokens": 2},
        "metrics": {"latencyMs": 125},
    }


@pytest.mark.parametrize(
    "second_metadata, expected_trace",
    [
        (
            {"usage": {"inputTokens": 11, "outputTokens": 3}},
            {"guardrail": {"action": "NONE", "details": {"topic": "safe"}}},
        ),
        (
            {
                "usage": {"inputTokens": 11, "outputTokens": 3},
                "trace": {"guardrail": {"action": "BLOCKED"}},
            },
            {"guardrail": {"action": "BLOCKED"}},
        ),
    ],
)
def test_aggregate_converse_stream_chunks__repeated_metadata__last_value_wins_per_key(
    second_metadata, expected_trace
):
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [
            {
                "metadata": {
                    "usage": {"inputTokens": 10, "outputTokens": 2},
                    "trace": {
                        "guardrail": {
                            "action": "NONE",
                            "details": {"topic": "safe"},
                        }
                    },
                    "serviceTier": {"type": "priority"},
                }
            },
            {"metadata": second_metadata},
        ]
    )

    assert result["usage"] == {"inputTokens": 11, "outputTokens": 3}
    assert result["trace"] == expected_trace
    assert result["serviceTier"] == {"type": "priority"}


def test_aggregate_converse_stream_chunks__optional_response_fields_none__does_not_copy_fields():
    result = chunks_aggregator.aggregate_converse_stream_chunks(
        [
            {
                "messageStop": {
                    "stopReason": "end_turn",
                    "additionalModelResponseFields": None,
                }
            },
            {
                "metadata": {
                    "usage": {"inputTokens": 10, "outputTokens": 2},
                    "metrics": {"latencyMs": 125},
                    "trace": None,
                    "serviceTier": None,
                    "performanceConfig": None,
                }
            },
        ]
    )

    assert result == {
        "output": {"message": {"role": "assistant", "content": [{"text": ""}]}},
        "stopReason": "end_turn",
        "usage": {"inputTokens": 10, "outputTokens": 2},
        "metrics": {"latencyMs": 125},
    }


def test_track_bedrock__converse_stream_tool_calls__trace_and_span_get_converse_layout(
    fake_backend,
):
    class _Client:
        def converse_stream(self, **kwargs: Any) -> Dict[str, Any]:
            events = _call("call_2", TOKYO, index=1) + _call("call_1", PARIS)
            return {"stream": iter(events), "ResponseMetadata": {}}

    client = track_bedrock(_Client())
    for _ in client.converse_stream(modelId="model", messages=[])["stream"]:
        pass
    opik.flush_tracker()

    [trace_tree] = fake_backend.trace_trees
    for logged in (trace_tree, trace_tree.spans[0]):
        assert logged.output["output"]["message"]["content"] == [PARIS_CALL, TOKYO_CALL]


def test_track_bedrock__converse_stream_response_fields__logged_in_span_metadata(
    fake_backend,
):
    class _Client:
        def converse_stream(self, **kwargs: Any) -> Dict[str, Any]:
            events = [
                {
                    "messageStop": {
                        "stopReason": "end_turn",
                        "additionalModelResponseFields": {"stop_sequence": "END"},
                    }
                },
                {
                    "metadata": {
                        "usage": {"inputTokens": 1, "outputTokens": 2},
                        "metrics": {"latencyMs": 7},
                        "trace": {"guardrail": {"modelOutput": ["ok"]}},
                        "serviceTier": {"type": "priority"},
                        "performanceConfig": {"latency": "optimized"},
                    }
                },
            ]
            return {"stream": iter(events), "ResponseMetadata": {}}

    client = track_bedrock(_Client())
    response = client.converse_stream(
        modelId="model",
        messages=[],
        serviceTier={"type": "flex"},
        performanceConfig={"latency": "standard"},
    )
    for _ in response["stream"]:
        pass
    opik.flush_tracker()

    # Response values replace the request's serviceTier and performanceConfig,
    # as they do for converse().
    expected_metadata = {
        "modelId": "model",
        "serviceTier": {"type": "priority"},
        "performanceConfig": {"latency": "optimized"},
        "created_from": "bedrock",
        "stopReason": "end_turn",
        "additionalModelResponseFields": {"stop_sequence": "END"},
        "usage": {"inputTokens": 1, "outputTokens": 2},
        "metrics": {"latencyMs": 7},
        "trace": {"guardrail": {"modelOutput": ["ok"]}},
        "ResponseMetadata": {},
    }
    expected_output = {
        "output": {"message": {"role": "assistant", "content": [{"text": ""}]}}
    }
    expected_trace = TraceModel(
        id=ANY_BUT_NONE,
        name="bedrock_converse_stream",
        input={"messages": []},
        output=expected_output,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        tags=["bedrock"],
        metadata=expected_metadata,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="bedrock_converse_stream",
                type="llm",
                input={"messages": []},
                output=expected_output,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                tags=["bedrock"],
                metadata=expected_metadata,
                last_updated_at=ANY_BUT_NONE,
                model="model",
                usage={
                    "completion_tokens": 2,
                    "prompt_tokens": 1,
                    "total_tokens": 3,
                    "original_usage.inputTokens": 1,
                    "original_usage.outputTokens": 2,
                },
                provider="bedrock",
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected_trace, fake_backend.trace_trees[0])
