import asyncio
from typing import Any, Dict, List

import pytest
from langchain_core.language_models import fake, fake_chat_models
from langchain_core.messages import HumanMessage

import opik
from opik.integrations.langchain.opik_tracer import OpikTracer
from ...testlib import ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

PROMPTS = ["p1", "p2", "p3"]


def _llm_span(name: str, span_input: Dict[str, Any]) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        name=name,
        input=span_input,
        output=ANY_DICT,
        metadata=ANY_DICT,
        type="llm",
        spans=[],
    )


def _llm_trace(name: str, span_input: Dict[str, Any]) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        name=name,
        input=span_input,
        output=ANY_DICT,
        metadata=ANY_DICT,
        spans=[_llm_span(name, span_input)],
    )


def _sorted_by_input(trace_trees: List[TraceModel]) -> List[TraceModel]:
    return sorted(trace_trees, key=lambda trace_tree: str(trace_tree.input))


def _generate(tracer: OpikTracer) -> None:
    fake.FakeListLLM(responses=["a", "b", "c"]).generate(PROMPTS, callbacks=[tracer])


def _batch(tracer: OpikTracer) -> None:
    fake.FakeListLLM(responses=["a", "b", "c"]).batch(
        PROMPTS, config={"callbacks": [tracer]}
    )


def _agenerate(tracer: OpikTracer) -> None:
    asyncio.run(
        fake.FakeListLLM(responses=["a", "b", "c"]).agenerate(
            PROMPTS, callbacks=[tracer]
        )
    )


@pytest.mark.parametrize("call", [_generate, _batch, _agenerate])
def test_opik_tracer__several_prompts_in_one_call__each_prompt_logs_its_own_trace(
    fake_backend, call
):
    tracer = OpikTracer()

    call(tracer)
    tracer.flush()

    EXPECTED_TRACE_TREES = [
        _llm_trace("FakeListLLM", {"prompts": [prompt]}) for prompt in PROMPTS
    ]
    assert len(fake_backend.trace_trees) == len(PROMPTS)
    for expected, actual in zip(
        EXPECTED_TRACE_TREES, _sorted_by_input(fake_backend.trace_trees)
    ):
        assert_equal(expected, actual)


def test_opik_tracer__several_chat_prompts_in_one_call__each_prompt_logs_its_own_trace(
    fake_backend,
):
    tracer = OpikTracer()

    fake_chat_models.FakeListChatModel(responses=["a", "b"]).generate(
        [[HumanMessage("p1")], [HumanMessage("p2")]], callbacks=[tracer]
    )
    tracer.flush()

    def chat_input(content: str) -> Dict[str, Any]:
        return {
            "messages": [
                [
                    {
                        "content": content,
                        "additional_kwargs": {},
                        "response_metadata": {},
                        "type": "human",
                        "name": None,
                        "id": ANY_BUT_NONE,
                    }
                ]
            ]
        }

    EXPECTED_TRACE_TREES = [
        _llm_trace("FakeListChatModel", chat_input(content)) for content in ["p1", "p2"]
    ]
    assert len(fake_backend.trace_trees) == 2
    for expected, actual in zip(
        EXPECTED_TRACE_TREES, _sorted_by_input(fake_backend.trace_trees)
    ):
        assert_equal(expected, actual)


def test_opik_tracer__several_prompts_under_tracked_function__prompts_are_sibling_spans(
    fake_backend,
):
    tracer = OpikTracer()

    @opik.track
    def run_batch() -> str:
        _generate(tracer)
        return "done"

    run_batch()
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        name="run_batch",
        input={},
        output={"output": "done"},
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                name="run_batch",
                input={},
                output={"output": "done"},
                type="general",
                spans=[
                    _llm_span("FakeListLLM", {"prompts": [prompt]})
                    for prompt in PROMPTS
                ],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
