import io
import json
from unittest import mock

import botocore.response
import botocore.session

import opik
from opik.integrations.bedrock import track_bedrock

MODEL_ID = "anthropic.claude-3-5-sonnet-20241022-v2:0"
# Larger than StreamingBody's 1 KiB iteration chunk, so a partial read is required.
BODY_TEXT = "chunk-" + ("x" * 1500)


def _invoke_model(client, text):
    raw = json.dumps(
        {
            "content": [{"type": "text", "text": text}],
            "usage": {"input_tokens": 3, "output_tokens": 5},
        }
    ).encode()
    response = {
        "body": botocore.response.StreamingBody(io.BytesIO(raw), len(raw)),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        return client.invoke_model(
            modelId=MODEL_ID,
            body=json.dumps({"messages": [{"role": "user", "content": "hi"}]}),
        )


def _tracked_client():
    return track_bedrock(
        botocore.session.get_session().create_client(
            "bedrock-runtime", region_name="us-east-1"
        )
    )


def _logged_span(fake_backend):
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.end_time is not None
    assert len(trace_tree.spans) == 1
    span = trace_tree.spans[0]
    assert span.end_time is not None
    return span


def test_invoke_model__body_iterated__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    joined = b"".join(response["body"])
    assert json.loads(joined)["content"][0]["text"] == BODY_TEXT

    span = _logged_span(fake_backend)
    assert span.output["body"]["content"][0]["text"] == BODY_TEXT
    assert span.usage["prompt_tokens"] == 3
    assert span.usage["completion_tokens"] == 5


def test_invoke_model__body_read_in_parts__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    first = response["body"].read(10)
    rest = response["body"].read()
    assert json.loads(first + rest)["content"][0]["text"] == BODY_TEXT

    span = _logged_span(fake_backend)
    assert span.output["body"]["content"][0]["text"] == BODY_TEXT
    assert span.usage["prompt_tokens"] == 3
    assert span.usage["completion_tokens"] == 5


def test_invoke_model__body_readlines__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    lines = response["body"].readlines()
    assert json.loads(b"".join(lines))["content"][0]["text"] == BODY_TEXT

    span = _logged_span(fake_backend)
    assert span.output["body"]["content"][0]["text"] == BODY_TEXT
    assert span.usage["prompt_tokens"] == 3
    assert span.usage["completion_tokens"] == 5
