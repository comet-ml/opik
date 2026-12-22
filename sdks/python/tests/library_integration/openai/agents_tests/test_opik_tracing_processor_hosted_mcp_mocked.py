import json
from typing import Any, Dict

import httpx2
import openai
from agents import (
    Agent,
    HostedMCPTool,
    OpenAIResponsesModel,
    Runner,
    set_trace_processors,
)

import opik
from opik.integrations.openai.agents import OpikTracingProcessor

from ..constants import MODEL_FOR_TESTS

FAKE_MCP_TOKEN = "fake-mcp-token"
FAKE_HEADER_VALUE = "fake-header-value"
MCP_TOOL_CONFIG = {
    "type": "mcp",
    "server_label": "docs",
    "server_url": "https://mcp.example.com",
    "require_approval": "never",
    "authorization": FAKE_MCP_TOKEN,
    "headers": {"X-Gateway-Key": FAKE_HEADER_VALUE},
}
RESPONSE: Dict[str, Any] = {
    "id": "resp_1",
    "object": "response",
    "created_at": 1_700_000_000,
    "model": MODEL_FOR_TESTS,
    "status": "completed",
    "output": [
        {
            "id": "msg_1",
            "type": "message",
            "role": "assistant",
            "status": "completed",
            "content": [{"type": "output_text", "text": "Done.", "annotations": []}],
        }
    ],
    "parallel_tool_calls": True,
    "tool_choice": "auto",
    "tools": [MCP_TOOL_CONFIG],
    "usage": {
        "input_tokens": 10,
        "input_tokens_details": {"cached_tokens": 0},
        "output_tokens": 2,
        "output_tokens_details": {"reasoning_tokens": 0},
        "total_tokens": 12,
    },
}


def test_opik_tracing_processor__hosted_mcp_tool_in_response__connection_options_left_out_of_metadata(
    fake_backend,
):
    def handler(request: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, json=RESPONSE)

    client = openai.AsyncOpenAI(
        api_key="fake-api-key",
        max_retries=0,
        http_client=httpx2.AsyncClient(transport=httpx2.MockTransport(handler)),
    )
    set_trace_processors(processors=[OpikTracingProcessor()])
    agent = Agent(
        name="Assistant",
        instructions="You are a helpful assistant",
        model=OpenAIResponsesModel(model=MODEL_FOR_TESTS, openai_client=client),
        tools=[HostedMCPTool(tool_config=dict(MCP_TOOL_CONFIG))],
    )

    Runner.run_sync(agent, "Search the docs")

    opik.flush_tracker()
    response_spans = [
        span
        for span in _iter_spans(fake_backend.trace_trees[0].spans)
        if span.name == "Response"
    ]
    assert len(response_spans) == 1
    metadata = response_spans[0].metadata
    (mcp_tool,) = metadata["tools"]
    assert "authorization" not in mcp_tool
    assert mcp_tool["headers"] == {"X-Gateway-Key": "***"}
    assert mcp_tool["server_url"] == "https://mcp.example.com"
    serialized = json.dumps(metadata, default=str)
    assert FAKE_MCP_TOKEN not in serialized
    assert FAKE_HEADER_VALUE not in serialized


def _iter_spans(spans):
    for span in spans:
        yield span
        yield from _iter_spans(span.spans)
