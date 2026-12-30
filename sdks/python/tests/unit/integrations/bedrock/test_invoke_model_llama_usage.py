import io
import json
from unittest import mock

import botocore.response
import botocore.session
import pytest

import opik
from opik.integrations.bedrock import track_bedrock


@pytest.mark.parametrize(
    "model_id",
    [
        "meta.llama3-1-70b-instruct-v1:0",
        "us.meta.llama3-1-70b-instruct-v1:0",
        "arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.meta.llama3-1-70b-instruct-v1:0",
        "arn:aws:bedrock:us-east-1:123456789012:application-inference-profile/a1b2c3d4e5f6",
    ],
)
def test_invoke_model__llama_response__usage_logged_for_any_model_id_form(
    fake_backend, model_id
):
    client = track_bedrock(
        botocore.session.get_session().create_client(
            "bedrock-runtime", region_name="us-east-1"
        )
    )
    raw = json.dumps(
        {
            "generation": "Hi",
            "prompt_token_count": 10,
            "generation_token_count": 5,
            "stop_reason": "stop",
        }
    ).encode()
    response = {
        "body": botocore.response.StreamingBody(io.BytesIO(raw), len(raw)),
        "ResponseMetadata": {"HTTPStatusCode": 200},
    }

    with mock.patch("botocore.client.BaseClient._make_api_call", return_value=response):
        client.invoke_model(modelId=model_id, body=json.dumps({"prompt": "Hello"}))[
            "body"
        ].read()
    opik.flush_tracker()

    assert fake_backend.trace_trees[0].spans[0].usage == {
        "prompt_tokens": 10,
        "completion_tokens": 5,
        "total_tokens": 15,
        "original_usage.inputTokens": 10,
        "original_usage.outputTokens": 5,
        "original_usage.totalTokens": 15,
    }
