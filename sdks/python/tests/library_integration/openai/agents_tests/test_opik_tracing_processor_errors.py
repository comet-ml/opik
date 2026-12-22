import pytest
from agents import (
    Agent,
    Runner,
    function_tool,
    set_trace_processors,
    trace,
    tracing,
)
from agents.testing import ScriptedModel, assistant_message, function_call

import opik
from opik.integrations.openai.agents import OpikTracingProcessor, span_data_parsers


@pytest.fixture(autouse=True)
def fresh_default_openai_client():
    # Override the directory-level fixture so offline tests never require OPENAI_API_KEY.
    yield


def _iter_spans(spans):
    for sp in spans:
        yield sp
        yield from _iter_spans(sp.spans)


def test_parse_span_error__none_returns_none():
    assert span_data_parsers.parse_span_error(None) is None


@pytest.mark.parametrize(
    "error,expected",
    [
        (
            {"message": "Error running tool (non-fatal)", "data": None},
            {
                "exception_type": "SpanError",
                "message": "Error running tool (non-fatal)",
                "traceback": "Error running tool (non-fatal)",
            },
        ),
        (
            {"message": "  Handoff invocation failed  ", "data": {}},
            {
                "exception_type": "SpanError",
                "message": "Handoff invocation failed",
                "traceback": "Handoff invocation failed",
            },
        ),
        (
            {
                "message": "Error running tool (non-fatal)",
                "data": {"secret_token": "sk-do-not-leak", "tool_name": "broken"},
            },
            {
                "exception_type": "SpanError",
                "message": "Error running tool (non-fatal)",
                "traceback": "Error running tool (non-fatal)",
            },
        ),
        (
            {"message": "", "data": {"error": "ignored"}},
            {
                "exception_type": "SpanError",
                "traceback": "SpanError",
            },
        ),
        (
            {"message": "   \n\t  ", "data": None},
            {
                "exception_type": "SpanError",
                "traceback": "SpanError",
            },
        ),
        (
            {"message": None, "data": None},
            {
                "exception_type": "SpanError",
                "traceback": "SpanError",
            },
        ),
    ],
)
def test_parse_span_error__maps_to_non_blank_error_info_without_leaking_data(
    error, expected
):
    result = span_data_parsers.parse_span_error(error)
    assert result == expected
    assert result is not None
    assert result["exception_type"].strip()
    assert result["traceback"].strip()


def test_opik_tracing_processor__failing_function_tool__logs_error_on_tool_span_only(
    fake_backend,
):
    project_name = "opik-test-openai-agents-errors"
    set_trace_processors(processors=[OpikTracingProcessor(project_name)])

    @function_tool
    def broken_tool(query: str) -> str:
        raise RuntimeError("sensitive_internal_db_password=12345")

    model = ScriptedModel(
        [
            [function_call("broken_tool", {"query": "status"}, call_id="call_1")],
            [assistant_message("Recovered after tool failure.")],
        ],
        emit_traces=True,
    )
    agent = Agent(
        name="RecoveryAgent",
        instructions="Call broken_tool and recover if it fails.",
        tools=[broken_tool],
        model=model,
    )

    result = Runner.run_sync(agent, "Check status")
    opik.flush_tracker()

    assert result.final_output == "Recovered after tool failure."
    assert len(fake_backend.trace_trees) == 1
    root_trace = fake_backend.trace_trees[0]
    assert root_trace.error_info is None

    all_spans = list(_iter_spans(root_trace.spans))
    tool_spans = [sp for sp in all_spans if sp.name == "broken_tool"]
    assert len(tool_spans) == 1
    tool_span = tool_spans[0]

    assert tool_span.error_info is not None
    assert tool_span.error_info["exception_type"] == "SpanError"
    assert tool_span.error_info["message"] == "Error running tool (non-fatal)"
    assert tool_span.error_info["traceback"] == "Error running tool (non-fatal)"
    assert "sensitive_internal_db_password" not in str(tool_span.error_info)

    healthy_spans = [sp for sp in all_spans if sp.name != "broken_tool"]
    assert healthy_spans
    assert all(sp.error_info is None for sp in healthy_spans)


def test_opik_tracing_processor__response_handoff_and_turn_span_errors__propagated(
    fake_backend,
):
    project_name = "opik-test-openai-agents-span-types"
    set_trace_processors(processors=[OpikTracingProcessor(project_name)])

    with trace("Agent workflow"):
        with tracing.turn_span(turn=1, agent_name="AgentA") as turn_sp:
            turn_sp.set_error({"message": "Invalid tool call", "data": {}})
        with tracing.response_span() as resp_sp:
            resp_sp.set_error({"message": "Error getting response", "data": None})
        with tracing.handoff_span(from_agent="A", to_agent="B") as handoff_sp:
            handoff_sp.set_error({"message": "Handoff invocation failed", "data": {}})
        with tracing.function_span("healthy_tool", input="{}"):
            pass

    opik.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    root_trace = fake_backend.trace_trees[0]
    assert root_trace.error_info is None

    spans_by_name = {sp.name: sp for sp in _iter_spans(root_trace.spans)}
    assert spans_by_name["Turn"].error_info == {
        "exception_type": "SpanError",
        "message": "Invalid tool call",
        "traceback": "Invalid tool call",
    }
    assert spans_by_name["Response"].error_info == {
        "exception_type": "SpanError",
        "message": "Error getting response",
        "traceback": "Error getting response",
    }
    assert spans_by_name["Handoff"].error_info == {
        "exception_type": "SpanError",
        "message": "Handoff invocation failed",
        "traceback": "Handoff invocation failed",
    }
    assert spans_by_name["healthy_tool"].error_info is None
