import logging
from typing import Any, Dict, List, Optional

import pytest

import opik
from opik.integrations.bedrock import track_bedrock
from opik.integrations.bedrock.converse import chunks_aggregator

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
