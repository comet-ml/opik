import io
import json
from typing import Any, Dict, Optional
from unittest import mock

import botocore.response
import botocore.session
import pytest

import opik
from opik.integrations import bedrock

from ....testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)

MODEL_ID = "anthropic.claude-3-5-sonnet-20241022-v2:0"
# Larger than StreamingBody's 1 KiB iteration chunk, so a partial read is required.
BODY_TEXT = "chunk-" + ("x" * 1500)
REQUEST_BODY = {"messages": [{"role": "user", "content": "hi"}]}
ERROR_INFO = ANY_DICT.containing(
    {
        "exception_type": "RuntimeError",
        "message": ANY_STRING,
        "traceback": ANY_STRING,
    }
)


class _FailingCloseStream(io.BytesIO):
    def close(self) -> None:
        raise RuntimeError("close failed")


def _response_payload(text: str) -> Dict[str, Any]:
    return {
        "content": [{"type": "text", "text": text}],
        "usage": {"input_tokens": 3, "output_tokens": 5},
    }


def _invoke_model(client, text, raw_stream=None):
    raw = json.dumps(_response_payload(text)).encode()
    response = {
        "body": botocore.response.StreamingBody(
            raw_stream if raw_stream is not None else io.BytesIO(raw),
            len(raw),
        ),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }
    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        return client.invoke_model(
            modelId=MODEL_ID,
            body=json.dumps(REQUEST_BODY),
        )


def _tracked_client():
    return bedrock.track_bedrock(
        botocore.session.get_session().create_client(
            "bedrock-runtime", region_name="us-east-1"
        )
    )


def _expected_trace(
    output_body: Optional[Dict[str, Any]],
    usage: Optional[Dict[str, Any]] = None,
    error_info: Optional[Any] = None,
) -> TraceModel:
    logged_input = {"body": REQUEST_BODY, "modelId": MODEL_ID}
    logged_output = None if output_body is None else {"body": output_body}
    return TraceModel(
        id=ANY_BUT_NONE,
        name="bedrock_invoke_model",
        input=logged_input,
        output=logged_output,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        tags=["bedrock", "invoke_model"],
        metadata=ANY_DICT,
        last_updated_at=ANY_BUT_NONE,
        error_info=error_info,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="bedrock_invoke_model",
                type="llm",
                input=logged_input,
                output=logged_output,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                tags=["bedrock", "invoke_model"],
                metadata=ANY_DICT.containing({"created_from": "bedrock"}),
                last_updated_at=ANY_BUT_NONE,
                model=MODEL_ID,
                usage=usage,
                provider="bedrock",
                error_info=error_info,
                spans=[],
                source="sdk",
            )
        ],
        source="sdk",
    )


def _assert_logged(fake_backend, expected_trace: TraceModel) -> None:
    opik.flush_tracker()
    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected_trace, fake_backend.trace_trees[0])


SUCCESS_USAGE = ANY_DICT.containing(
    {
        "prompt_tokens": 3,
        "completion_tokens": 5,
        "total_tokens": 8,
    }
)


def test_invoke_model__body_iterated__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    joined = b"".join(response["body"])
    assert json.loads(joined)["content"][0]["text"] == BODY_TEXT

    _assert_logged(
        fake_backend,
        _expected_trace(_response_payload(BODY_TEXT), usage=SUCCESS_USAGE),
    )


def test_invoke_model__body_read_in_parts__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    first = response["body"].read(10)
    rest = response["body"].read()
    assert json.loads(first + rest)["content"][0]["text"] == BODY_TEXT

    _assert_logged(
        fake_backend,
        _expected_trace(_response_payload(BODY_TEXT), usage=SUCCESS_USAGE),
    )


def test_invoke_model__body_readlines__logs_full_output_and_usage(fake_backend):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    lines = response["body"].readlines()
    assert json.loads(b"".join(lines))["content"][0]["text"] == BODY_TEXT

    _assert_logged(
        fake_backend,
        _expected_trace(_response_payload(BODY_TEXT), usage=SUCCESS_USAGE),
    )


def test_invoke_model__body_read_zero_then_read__logs_full_output_and_usage(
    fake_backend,
):
    client = _tracked_client()
    response = _invoke_model(client, BODY_TEXT)

    assert response["body"].read(0) == b""
    body = response["body"].read()
    assert json.loads(body)["content"][0]["text"] == BODY_TEXT

    _assert_logged(
        fake_backend,
        _expected_trace(_response_payload(BODY_TEXT), usage=SUCCESS_USAGE),
    )


def test_invoke_model__body_close_raises__logs_error_info(fake_backend):
    client = _tracked_client()
    raw = json.dumps(_response_payload(BODY_TEXT)).encode()
    response = _invoke_model(client, BODY_TEXT, raw_stream=_FailingCloseStream(raw))

    with pytest.raises(RuntimeError, match="close failed"):
        response["body"].close()

    _assert_logged(
        fake_backend,
        _expected_trace(None, error_info=ERROR_INFO),
    )
