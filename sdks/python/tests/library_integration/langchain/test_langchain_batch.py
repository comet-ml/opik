import asyncio

import pytest
from langchain_core.language_models import fake, fake_chat_models
from langchain_core.messages import HumanMessage

import opik
from opik.integrations.langchain.opik_tracer import OpikTracer

PROMPTS = ["p1", "p2", "p3"]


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

    assert len(fake_backend.trace_trees) == len(PROMPTS)
    for trace_tree in fake_backend.trace_trees:
        assert trace_tree.end_time is not None
        assert len(trace_tree.spans) == 1
        assert trace_tree.spans[0].input == trace_tree.input
        assert trace_tree.spans[0].spans == []
    assert sorted(tree.input["prompts"][0] for tree in fake_backend.trace_trees) == (
        PROMPTS
    )


def test_opik_tracer__several_chat_prompts_in_one_call__each_prompt_logs_its_own_trace(
    fake_backend,
):
    tracer = OpikTracer()

    fake_chat_models.FakeListChatModel(responses=["a", "b"]).generate(
        [[HumanMessage("p1")], [HumanMessage("p2")]], callbacks=[tracer]
    )
    tracer.flush()

    assert len(fake_backend.trace_trees) == 2
    assert sorted(
        tree.spans[0].input["messages"][0][0]["content"]
        for tree in fake_backend.trace_trees
    ) == ["p1", "p2"]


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

    assert len(fake_backend.trace_trees) == 1
    tracked_span = fake_backend.trace_trees[0].spans[0]
    assert tracked_span.name == "run_batch"
    assert sorted(span.input["prompts"][0] for span in tracked_span.spans) == PROMPTS
    for llm_span in tracked_span.spans:
        assert llm_span.spans == []
        assert llm_span.end_time is not None
