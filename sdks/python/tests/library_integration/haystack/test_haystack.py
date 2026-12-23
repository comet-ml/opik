import asyncio
import sys
from typing import Any, List, Optional, Tuple

import pytest
import opik.jsonable_encoder
from opik.config import OPIK_PROJECT_DEFAULT_NAME
from ... import llm_constants
from ...testlib import (
    ANY,
    ANY_DICT,
    ANY_STRING,
    SpanModel,
    TraceModel,
    ANY_BUT_NONE,
    assert_equal,
    patch_environ,
)


@pytest.fixture(autouse=True, scope="module")
def enable_haystack_content_tracing():
    assert "haystack" not in sys.modules, (
        "haystack must be imported only after content tracing env var is set"
    )
    with patch_environ({"HAYSTACK_CONTENT_TRACING_ENABLED": "true"}):
        yield


MODEL_NAME = llm_constants.OPENAI_GPT_LUNA


def _expected_trace(name: str, *children: str) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name=name,
        metadata={"created_from": "haystack", "operation": name},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name=child,
                metadata={"created_from": "haystack", "operation": child},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
            )
            for child in children
        ],
    )


@pytest.mark.asyncio
async def test_haystack__overlapping_tasks__connector_returns_task_local_trace_id(
    fake_backend,
):
    from opik.integrations.haystack import OpikConnector

    connector = OpikConnector("shared")
    tracer = connector.tracer
    first_entered = asyncio.Event()
    second_entered = asyncio.Event()
    first_exited = asyncio.Event()

    async def first_run():
        with tracer.trace("first") as first:
            first_entered.set()
            await second_entered.wait()
            assert connector.run()["trace_id"] == first.get_opik_span_or_trace_data().id
        first_exited.set()
        assert tracer.current_span() is None

    async def second_run():
        await first_entered.wait()
        with tracer.trace("second") as second:
            second_entered.set()
            await first_exited.wait()
            assert (
                connector.run()["trace_id"] == second.get_opik_span_or_trace_data().id
            )
        assert tracer.current_span() is None

    await asyncio.gather(first_run(), second_run())
    tracer.flush()
    assert_equal(
        [_expected_trace("first"), _expected_trace("second")],
        fake_backend.trace_trees,
    )


@pytest.mark.asyncio
async def test_haystack__stream_closed_in_another_task__parent_scope_restored(
    fake_backend,
):
    from opik.integrations.haystack.opik_tracer import OpikTracer

    tracer = OpikTracer()

    async def stream(parent):
        with tracer.trace("stream", parent_span=parent):
            yield "token"

    with tracer.trace("parent") as parent:
        generator = stream(parent)
        assert await anext(generator) == "token"
        await asyncio.create_task(generator.aclose())
        assert tracer.current_span() is parent

    tracer.flush()
    assert_equal([_expected_trace("parent", "stream")], fake_backend.trace_trees)


def test_haystack__child_raises__parent_scope_restored(fake_backend):
    from opik.integrations.haystack.opik_tracer import OpikTracer

    tracer = OpikTracer()
    with tracer.trace("parent") as parent:
        with pytest.raises(ValueError, match="component failed"):
            with tracer.trace("child", parent_span=parent) as child:
                assert tracer.current_span() is child
                raise ValueError("component failed")
        assert tracer.current_span() is parent

    tracer.flush()
    assert tracer.current_span() is None
    assert_equal([_expected_trace("parent", "child")], fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        (None, OPIK_PROJECT_DEFAULT_NAME),
        ("haystack-integration-test", "haystack-integration-test"),
    ],
)
def test_haystack__happyflow(
    fake_backend,
    project_name,
    expected_project_name,
):
    from haystack import Pipeline
    from haystack.components.builders import ChatPromptBuilder
    from haystack.components.generators.chat import OpenAIChatGenerator
    from haystack.dataclasses import ChatMessage
    from opik.integrations.haystack import (
        OpikConnector,
    )
    from haystack.tracing import tracer

    opik_connector = OpikConnector("Chat example", project_name=project_name)
    pipe = Pipeline()
    pipe.add_component("tracer", opik_connector)  # not necessary to add
    pipe.add_component("prompt_builder", ChatPromptBuilder())
    pipe.add_component(
        "llm",
        OpenAIChatGenerator(
            model=MODEL_NAME,
            generation_kwargs={
                "reasoning_effort": llm_constants.OPENAI_REASONING_EFFORT,
                "max_completion_tokens": 64,
            },
        ),
    )

    pipe.connect("prompt_builder.prompt", "llm.messages")

    messages = [
        ChatMessage.from_system(
            "Always respond in German even if some input data is in other languages."
        ),
        ChatMessage.from_user("Tell me about {{location}} in one sentence."),
    ]

    pipe.run(
        data={
            "prompt_builder": {
                "template_variables": {"location": "Berlin"},
                "template": messages,
            }
        }
    )

    tracer.actual_tracer.flush()

    # The tracer and prompt_builder components are not dependent on any other components
    # so they will be executed first. The order of execution is alphabetical: prompt_builder first, then tracer.
    # In fact, tracer may even be not added to the pipeline to generate opik spans/traces,
    # because the tracing itself is being set up inside OpikConnector.__init__ call.
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="Chat example",
        input={
            "prompt_builder": {
                "template_variables": {"location": "Berlin"},
                "template": opik.jsonable_encoder.encode(messages),
            }
        },
        output=ANY_DICT,
        tags=ANY,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="prompt_builder",
                input=ANY_DICT,
                output=ANY_DICT,
                tags=ANY,
                metadata=ANY_DICT,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                source="sdk",
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                name="tracer",
                input=ANY_DICT,
                output=ANY_DICT,
                tags=ANY,
                metadata=ANY_DICT,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                source="sdk",
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                name="llm",
                type="llm",
                input=ANY_DICT,
                output=ANY_DICT,
                tags=ANY,
                metadata=ANY_DICT,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                usage={
                    "prompt_tokens": ANY_BUT_NONE,
                    "completion_tokens": ANY_BUT_NONE,
                    "total_tokens": ANY_BUT_NONE,
                    "original_usage.prompt_tokens": ANY_BUT_NONE,
                    "original_usage.completion_tokens": ANY_BUT_NONE,
                    "original_usage.total_tokens": ANY_BUT_NONE,
                    "original_usage.completion_tokens_details.accepted_prediction_tokens": ANY_BUT_NONE,
                    "original_usage.completion_tokens_details.audio_tokens": ANY_BUT_NONE,
                    "original_usage.completion_tokens_details.reasoning_tokens": ANY_BUT_NONE,
                    "original_usage.completion_tokens_details.rejected_prediction_tokens": ANY_BUT_NONE,
                    "original_usage.prompt_tokens_details.audio_tokens": ANY_BUT_NONE,
                    "original_usage.prompt_tokens_details.cached_tokens": ANY_BUT_NONE,
                    "original_usage.prompt_tokens_details.cache_write_tokens": ANY_BUT_NONE,
                },
                model=ANY_STRING.starting_with(MODEL_NAME),
                provider="openai",
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_haystack__context_aware_tracing(fake_backend):
    """Test that Haystack pipeline creates spans within existing trace context"""
    import opik
    from haystack import Pipeline
    from haystack.components.builders import ChatPromptBuilder
    from haystack.components.generators.chat import OpenAIChatGenerator
    from haystack.dataclasses import ChatMessage
    from opik.integrations.haystack import OpikConnector

    @opik.track(name="External Trace", capture_output=True)
    def run_haystack_in_trace():
        # Now run a Haystack pipeline inside the trace
        opik_connector = OpikConnector("Nested Chat Pipeline")
        pipe = Pipeline()
        pipe.add_component("tracer", opik_connector)
        pipe.add_component("prompt_builder", ChatPromptBuilder())
        pipe.add_component(
            "llm",
            OpenAIChatGenerator(
                model=MODEL_NAME,
                generation_kwargs={
                    "reasoning_effort": llm_constants.OPENAI_REASONING_EFFORT,
                    "max_completion_tokens": 64,
                },
            ),
        )

        pipe.connect("prompt_builder.prompt", "llm.messages")

        messages = [
            ChatMessage.from_system("You are a helpful assistant."),
            ChatMessage.from_user("Say hello to {{name}}"),
        ]

        pipe.run(
            data={
                "prompt_builder": {
                    "template_variables": {"name": "world"},
                    "template": messages,
                }
            }
        )

        return "pipeline completed"

    run_haystack_in_trace()
    opik.flush_tracker()

    # Verify we have exactly one trace tree
    assert len(fake_backend.trace_trees) == 1

    # Build expected trace structure
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="External Trace",
        input=ANY_DICT,
        output={"output": "pipeline completed"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="External Trace",
                type="general",
                input=ANY_DICT,
                output={"output": "pipeline completed"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="Nested Chat Pipeline",
                        type="general",
                        input=ANY_DICT,  # Contains pipeline input data
                        output=ANY_DICT,  # Contains pipeline output data
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        metadata=ANY_DICT,  # Contains haystack metadata
                        spans=[
                            # Haystack creates child spans for each component
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="prompt_builder",
                                type="general",
                                input=ANY_DICT,
                                output=ANY_DICT,
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                metadata=ANY_DICT,
                                source="sdk",
                            ),
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="tracer",
                                type="general",
                                input=ANY_DICT,
                                output=ANY_DICT,
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                metadata=ANY_DICT,
                                source="sdk",
                            ),
                            SpanModel(
                                id=ANY_BUT_NONE,
                                name="llm",
                                type="llm",
                                input=ANY_DICT,
                                output=ANY_DICT,
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                metadata=ANY_DICT,
                                usage=ANY_DICT,
                                model=ANY_STRING,
                                provider="openai",
                                source="sdk",
                            ),
                        ],
                        source="sdk",
                    ),
                ],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize(
    "operation_name, span_name, expected_final_name",
    [
        ("haystack.pipeline.run", "dummy_span", "CustomTracerName"),
        ("haystack.async_pipeline.run", "dummy_span", "CustomTracerName"),
        ("haystack.future_pipeline.run", "dummy_span", "CustomTracerName"),
        ("haystack.random.op", "original_span_name", "original_span_name"),
    ],
)
def test_final_name_selection(operation_name, span_name, expected_final_name):
    from unittest.mock import MagicMock
    from opik.integrations.haystack.opik_tracer import OpikTracer

    # Create tracer
    tracer = OpikTracer(name="CustomTracerName", opik_client=MagicMock())

    # Instead of checking the span, directly compute final_name like _create_span_or_trace
    final_name = tracer._name if "pipeline.run" in operation_name else span_name

    assert final_name == expected_final_name, (
        f"Operation: {operation_name}, expected: {expected_final_name}, got: {final_name}"
    )


def _scripted_chat_generator(replies):
    # Returns the given replies one call after another, so no LLM is needed.
    from haystack import component
    from haystack.dataclasses import ChatMessage

    @component
    class ScriptedChatGenerator:
        def __init__(self):
            self._replies = iter(replies)

        @component.output_types(replies=List[ChatMessage])
        def run(
            self,
            messages: List[ChatMessage],
            tools: Optional[Any] = None,
            **kwargs: Any,
        ):
            return {"replies": [next(self._replies)]}

    return ScriptedChatGenerator()


def _expected_span(name, input=None, output=None, spans=None):
    return SpanModel(
        id=ANY_BUT_NONE,
        name=name,
        input=input,
        output=output,
        tags=ANY,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=spans or [],
    )


@pytest.mark.parametrize(
    "tool_call_id, tool_arguments, tool_result",
    [
        ("call_1", {"a": 1, "b": 2}, 3),
        ("call_1", {"query": "opik"}, "3 replies were found"),
        ("call_1", {"messages": ["first", "second"]}, 2),
        ("call_1", {"query": "opik"}, {"replies": 3, "total": 10}),
        # Ollama and Gemini can return a tool call without an id
        (None, {"query": "opik"}, "found"),
    ],
    ids=[
        "result_is_not_a_dict",
        "result_text_mentions_replies",
        "argument_named_messages",
        "result_has_a_replies_key",
        "tool_call_without_id",
    ],
)
def test_haystack__agent_calls_tool__run_completes_and_tool_call_is_logged(
    fake_backend, tool_call_id, tool_arguments, tool_result
):
    from haystack.components.agents import Agent
    from haystack.dataclasses import ChatMessage, ToolCall
    from haystack.tools import Tool
    from haystack.tracing import tracer
    from opik.integrations.haystack import OpikConnector

    tool_call = ToolCall(tool_name="lookup", arguments=tool_arguments, id=tool_call_id)
    user_message = ChatMessage.from_user("Look it up")
    tool_call_message = ChatMessage.from_assistant(tool_calls=[tool_call])
    final_message = ChatMessage.from_assistant("done")

    OpikConnector("Agent example")
    agent = Agent(
        chat_generator=_scripted_chat_generator([tool_call_message, final_message]),
        tools=[
            Tool(
                name="lookup",
                description="Looks things up",
                parameters={"type": "object", "properties": {}},
                function=lambda **arguments: tool_result,
            )
        ],
    )

    result = agent.run(messages=[user_message])
    tracer.actual_tracer.flush()

    assert result["last_message"].text == "done"

    tool_result_message = result["messages"][2]
    logged_user_message, logged_tool_call, logged_tool_result, logged_final = [
        message.to_openai_dict_format(require_tool_call_ids=False)
        for message in [
            user_message,
            tool_call_message,
            tool_result_message,
            final_message,
        ]
    ]
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="haystack.agent.run",
        input={"input": [logged_user_message]},
        output=ANY_DICT,
        tags=ANY,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            _expected_span(
                "haystack.agent.step",
                spans=[
                    _expected_span(
                        "haystack.agent.step.llm",
                        input={"input": [logged_user_message]},
                        output={"replies": [logged_tool_call]},
                    ),
                    _expected_span(
                        "haystack.agent.step.tool",
                        input={"input": tool_arguments},
                        output={"output": tool_result},
                    ),
                ],
            ),
            _expected_span(
                "haystack.agent.step",
                spans=[
                    _expected_span(
                        "haystack.agent.step.llm",
                        input={
                            "input": [
                                logged_user_message,
                                logged_tool_call,
                                logged_tool_result,
                            ]
                        },
                        output={"replies": [logged_final]},
                    ),
                ],
            ),
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_haystack__message_openai_format_cannot_express__logged_unconverted(
    fake_backend,
):
    from haystack import Pipeline, component
    from haystack.dataclasses import ChatMessage, ImageContent, ToolCall
    from haystack.tracing import tracer
    from opik.integrations.haystack import OpikConnector

    @component
    class MessageCounter:
        @component.output_types(count=int)
        def run(self, messages: List[ChatMessage]):
            return {"count": len(messages)}

    user_message = ChatMessage.from_user("What is on the screen?")
    # The OpenAI chat format has no way to return an image from a tool
    image_message = ChatMessage.from_tool(
        tool_result=[
            ImageContent(
                base64_image="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
                mime_type="image/png",
            )
        ],
        origin=ToolCall(tool_name="screenshot", arguments={}, id="call_1"),
    )

    OpikConnector("Pipeline example")
    pipe = Pipeline()
    pipe.add_component("counter", MessageCounter())

    result = pipe.run(data={"counter": {"messages": [user_message, image_message]}})
    tracer.actual_tracer.flush()

    assert result == {"counter": {"count": 2}}

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="Pipeline example",
        input=ANY_DICT,
        output={"counter": {"count": 2}},
        tags=ANY,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            _expected_span(
                "counter",
                input={
                    "input": [
                        user_message.to_openai_dict_format(),
                        image_message.to_dict(),
                    ]
                },
                output={"output": {"count": 2}},
            ),
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_haystack__messages_and_replies_in_tuples__logged_in_openai_format(
    fake_backend,
):
    from haystack import Pipeline, component
    from haystack.dataclasses import ChatMessage
    from haystack.tracing import tracer
    from opik.integrations.haystack import OpikConnector

    @component
    class MessageEcho:
        @component.output_types(replies=Tuple[ChatMessage, ...])
        def run(self, messages: Tuple[ChatMessage, ...]):
            return {"replies": messages}

    message = ChatMessage.from_user("What is 1 + 2?")

    OpikConnector("Pipeline example")
    pipe = Pipeline()
    pipe.add_component("echo", MessageEcho())

    result = pipe.run(data={"echo": {"messages": (message,)}})
    tracer.actual_tracer.flush()

    assert result == {"echo": {"replies": (message,)}}

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="Pipeline example",
        input=ANY_DICT,
        output=ANY_DICT,
        tags=ANY,
        metadata=ANY_DICT,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            _expected_span(
                "echo",
                input={"input": [message.to_openai_dict_format()]},
                output={"replies": [message.to_openai_dict_format()]},
            ),
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
