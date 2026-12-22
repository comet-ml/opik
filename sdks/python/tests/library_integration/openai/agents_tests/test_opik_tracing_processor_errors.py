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
from ....testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)


@pytest.fixture(autouse=True)
def fresh_default_openai_client():
    # Override the directory-level fixture so offline tests never require OPENAI_API_KEY.
    yield


@pytest.mark.parametrize("error", [None, "not-a-mapping", 123, ["list"]])
def test_parse_span_error__none_or_non_mapping_returns_none(error):
    assert span_data_parsers.parse_span_error(error) is None  # type: ignore[arg-type]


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
            {
                "message": "Error getting response",
                "data": {"error": "Rate limit exceeded"},
            },
            {
                "exception_type": "SpanError",
                "message": "Error getting response: Rate limit exceeded",
                "traceback": "Error getting response: Rate limit exceeded",
            },
        ),
        (
            {
                "message": "Error getting response",
                "data": {"error": "Error getting response"},
            },
            {
                "exception_type": "SpanError",
                "message": "Error getting response",
                "traceback": "Error getting response",
            },
        ),
        (
            {"message": "", "data": {"error": "Upstream timeout"}},
            {
                "exception_type": "SpanError",
                "message": "Upstream timeout",
                "traceback": "Upstream timeout",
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
                "data": {
                    "secret_token": "sk-do-not-leak",
                    "tool_name": "broken",
                    "error": {"nested": "non-string-ignored"},
                },
            },
            {
                "exception_type": "SpanError",
                "message": "Error running tool (non-fatal)",
                "traceback": "Error running tool (non-fatal)",
            },
        ),
        (
            {"message": "", "data": {"error": "   "}},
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
def test_parse_span_error__maps_to_non_blank_error_info_without_leaking_extra_data(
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

    expected_tool_error = (
        "Error running tool (non-fatal): "
        "Tool execution failed. Error details are redacted."
    )
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="Agent workflow",
        project_name=project_name,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info=None,
        metadata={
            "created_from": "openai-agents",
            "agents-trace-id": ANY_STRING.starting_with("trace"),
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="Task",
                type="general",
                project_name=project_name,
                end_time=ANY_BUT_NONE,
                last_updated_at=ANY_BUT_NONE,
                error_info=None,
                metadata=ANY_DICT,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        name="RecoveryAgent",
                        type="general",
                        project_name=project_name,
                        output={"output": "str"},
                        end_time=ANY_BUT_NONE,
                        last_updated_at=ANY_BUT_NONE,
                        error_info=None,
                        metadata=ANY_DICT,
                        spans=[
                            SpanModel(
                                id=ANY_BUT_NONE,
                                start_time=ANY_BUT_NONE,
                                name="Turn",
                                type="general",
                                project_name=project_name,
                                end_time=ANY_BUT_NONE,
                                last_updated_at=ANY_BUT_NONE,
                                error_info=None,
                                metadata=ANY_DICT,
                                spans=[
                                    SpanModel(
                                        id=ANY_BUT_NONE,
                                        start_time=ANY_BUT_NONE,
                                        name="Generation",
                                        type="llm",
                                        project_name=project_name,
                                        provider=ANY_BUT_NONE,
                                        end_time=ANY_BUT_NONE,
                                        last_updated_at=ANY_BUT_NONE,
                                        error_info=None,
                                        metadata=ANY_DICT,
                                    ),
                                    SpanModel(
                                        id=ANY_BUT_NONE,
                                        start_time=ANY_BUT_NONE,
                                        name="broken_tool",
                                        type="tool",
                                        project_name=project_name,
                                        input={"input": '{"query":"status"}'},
                                        output=ANY_DICT,
                                        end_time=ANY_BUT_NONE,
                                        last_updated_at=ANY_BUT_NONE,
                                        error_info={
                                            "exception_type": "SpanError",
                                            "message": expected_tool_error,
                                            "traceback": expected_tool_error,
                                        },
                                        metadata=ANY_DICT,
                                    ),
                                ],
                            ),
                            SpanModel(
                                id=ANY_BUT_NONE,
                                start_time=ANY_BUT_NONE,
                                name="Turn",
                                type="general",
                                project_name=project_name,
                                end_time=ANY_BUT_NONE,
                                last_updated_at=ANY_BUT_NONE,
                                error_info=None,
                                metadata=ANY_DICT,
                                spans=[
                                    SpanModel(
                                        id=ANY_BUT_NONE,
                                        start_time=ANY_BUT_NONE,
                                        name="Generation",
                                        type="llm",
                                        project_name=project_name,
                                        provider=ANY_BUT_NONE,
                                        end_time=ANY_BUT_NONE,
                                        last_updated_at=ANY_BUT_NONE,
                                        error_info=None,
                                        metadata=ANY_DICT,
                                    ),
                                ],
                            ),
                        ],
                    ),
                ],
            ),
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_opik_tracing_processor__response_handoff_and_turn_span_errors__propagated(
    fake_backend,
):
    project_name = "opik-test-openai-agents-span-types"
    set_trace_processors(processors=[OpikTracingProcessor(project_name)])

    with trace("Agent workflow"):
        with tracing.turn_span(turn=1, agent_name="AgentA") as turn_sp:
            turn_sp.set_error({"message": "Invalid tool call", "data": {}})
        with tracing.response_span() as resp_sp:
            resp_sp.set_error(
                {
                    "message": "Error getting response",
                    "data": {"error": "Rate limit exceeded"},
                }
            )
        with tracing.handoff_span(from_agent="A", to_agent="B") as handoff_sp:
            handoff_sp.set_error({"message": "Handoff invocation failed", "data": {}})
        with tracing.function_span("healthy_tool", input="{}"):
            pass

    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        name="Agent workflow",
        project_name=project_name,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        error_info=None,
        metadata={
            "created_from": "openai-agents",
            "agents-trace-id": ANY_STRING.starting_with("trace"),
        },
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="Turn",
                type="general",
                project_name=project_name,
                end_time=ANY_BUT_NONE,
                last_updated_at=ANY_BUT_NONE,
                error_info={
                    "exception_type": "SpanError",
                    "message": "Invalid tool call",
                    "traceback": "Invalid tool call",
                },
                metadata=ANY_DICT,
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="Response",
                type="llm",
                project_name=project_name,
                end_time=ANY_BUT_NONE,
                last_updated_at=ANY_BUT_NONE,
                error_info={
                    "exception_type": "SpanError",
                    "message": "Error getting response: Rate limit exceeded",
                    "traceback": "Error getting response: Rate limit exceeded",
                },
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="Handoff",
                type="general",
                project_name=project_name,
                end_time=ANY_BUT_NONE,
                last_updated_at=ANY_BUT_NONE,
                error_info={
                    "exception_type": "SpanError",
                    "message": "Handoff invocation failed",
                    "traceback": "Handoff invocation failed",
                },
                metadata=ANY_DICT,
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                name="healthy_tool",
                type="tool",
                project_name=project_name,
                input={"input": "{}"},
                end_time=ANY_BUT_NONE,
                last_updated_at=ANY_BUT_NONE,
                error_info=None,
                metadata=ANY_DICT,
            ),
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
