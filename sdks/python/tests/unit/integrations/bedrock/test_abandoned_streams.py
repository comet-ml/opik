import gc
import io
import json
from unittest import mock

import botocore.eventstream
import botocore.response
import botocore.session
import pytest

import opik
from opik.integrations.bedrock import track_bedrock

MODEL_ID = "anthropic.claude-3-5-sonnet-20241022-v2:0"


def _make_tracked_client():
    return track_bedrock(
        botocore.session.get_session().create_client(
            "bedrock-runtime", region_name="us-east-1"
        )
    )


class _FakeEventStream(botocore.eventstream.EventStream):
    def __init__(self, items):
        self._items = items

    def __iter__(self):
        return iter(self._items)


def test_converse_stream__dropped_without_iterating__ends_span_and_trace(fake_backend):
    client = _make_tracked_client()
    events = [
        {"contentBlockDelta": {"delta": {"text": "hello"}}},
        {"messageStop": {"stopReason": "end_turn"}},
    ]
    response = {
        "stream": iter(events),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.converse_stream(
            modelId=MODEL_ID,
            messages=[{"role": "user", "content": [{"text": "hi"}]}],
        )

    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    assert trace_tree.spans[0].end_time is not None
    assert trace_tree.spans[0].error_info is None


def test_converse_stream__early_break__ends_span_once_with_partial_output(fake_backend):
    client = _make_tracked_client()
    events = [
        {"contentBlockDelta": {"delta": {"text": "first"}}},
        {"contentBlockDelta": {"delta": {"text": " second"}}},
        {"messageStop": {"stopReason": "end_turn"}},
    ]
    response = {
        "stream": iter(events),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.converse_stream(
            modelId=MODEL_ID,
            messages=[{"role": "user", "content": [{"text": "hi"}]}],
        )

    for _ in result["stream"]:
        break
    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is None
    assert span.output["output"]["message"]["content"][0]["text"] == "first"


def test_converse_stream__exception_during_iteration__records_error_info(fake_backend):
    client = _make_tracked_client()

    def _failing_stream():
        yield {"contentBlockDelta": {"delta": {"text": "partial"}}}
        raise RuntimeError("stream failed")

    response = {
        "stream": _failing_stream(),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.converse_stream(
            modelId=MODEL_ID,
            messages=[{"role": "user", "content": [{"text": "hi"}]}],
        )

    with pytest.raises(RuntimeError, match="stream failed"):
        list(result["stream"])
    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is not None
    assert span.error_info["exception_type"] == "RuntimeError"


def test_invoke_model_with_response_stream__dropped_without_iterating__ends_span_and_trace(
    fake_backend,
):
    client = _make_tracked_client()
    chunk_bytes = json.dumps(
        {
            "type": "content_block_delta",
            "index": 0,
            "delta": {"type": "text_delta", "text": "hello"},
        }
    ).encode()
    response = {
        "body": _FakeEventStream([{"chunk": {"bytes": chunk_bytes}}]),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.invoke_model_with_response_stream(
            modelId=MODEL_ID,
            body=json.dumps({"messages": [{"role": "user", "content": "hi"}]}),
        )

    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    assert trace_tree.spans[0].end_time is not None
    assert trace_tree.spans[0].error_info is None


def test_invoke_model_with_response_stream__early_break__ends_span_once_with_partial_output(
    fake_backend,
):
    client = _make_tracked_client()
    chunk1 = json.dumps(
        {
            "type": "content_block_delta",
            "index": 0,
            "delta": {"type": "text_delta", "text": "part1"},
        }
    ).encode()
    chunk2 = json.dumps(
        {
            "type": "content_block_delta",
            "index": 0,
            "delta": {"type": "text_delta", "text": "part2"},
        }
    ).encode()
    response = {
        "body": _FakeEventStream(
            [{"chunk": {"bytes": chunk1}}, {"chunk": {"bytes": chunk2}}]
        ),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.invoke_model_with_response_stream(
            modelId=MODEL_ID,
            body=json.dumps({"messages": [{"role": "user", "content": "hi"}]}),
        )

    for _ in result["body"]:
        break
    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    assert span.error_info is None
    assert span.output["body"]["content"][0]["text"] == "part1"


def test_invoke_model__body_dropped_without_reading__ends_span_and_trace(fake_backend):
    client = _make_tracked_client()
    raw = json.dumps(
        {
            "content": [{"type": "text", "text": "hello"}],
            "usage": {"input_tokens": 1, "output_tokens": 1},
        }
    ).encode()
    response = {
        "body": botocore.response.StreamingBody(io.BytesIO(raw), len(raw)),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.invoke_model(
            modelId=MODEL_ID,
            body=json.dumps({"messages": [{"role": "user", "content": "hi"}]}),
        )

    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    assert trace_tree.spans[0].end_time is not None
    assert trace_tree.spans[0].error_info is None


def test_invoke_model__read_then_gc__preserves_logged_output(fake_backend):
    client = _make_tracked_client()
    raw = json.dumps(
        {
            "content": [{"type": "text", "text": "kept"}],
            "usage": {"input_tokens": 1, "output_tokens": 1},
        }
    ).encode()
    response = {
        "body": botocore.response.StreamingBody(io.BytesIO(raw), len(raw)),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        result = client.invoke_model(
            modelId=MODEL_ID,
            body=json.dumps({"messages": [{"role": "user", "content": "hi"}]}),
        )

    result["body"].read()
    del result
    del response
    gc.collect()
    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    assert trace_tree.spans[0].output["body"]["content"][0]["text"] == "kept"
