import asyncio
from typing import Any, Dict, List, Optional

import pytest
from langchain_core.language_models import fake, fake_chat_models, llms
from langchain_core.messages import BaseMessage, HumanMessage
from langchain_core.runnables import RunnableLambda

import opik
from opik import opik_context
from opik.integrations.langchain.opik_tracer import OpikTracer
from ...testlib import ANY, ANY_BUT_NONE, ANY_DICT, SpanModel, TraceModel, assert_equal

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

    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None

    EXPECTED_TRACE_TREES = [
        _llm_trace("FakeListLLM", {"prompts": [prompt]}) for prompt in PROMPTS
    ]
    assert len(fake_backend.trace_trees) == len(PROMPTS)
    for expected, actual in zip(
        EXPECTED_TRACE_TREES, _sorted_by_input(fake_backend.trace_trees)
    ):
        assert_equal(expected, actual)


def _chat_generate(tracer: OpikTracer, messages: List[List[BaseMessage]]) -> None:
    fake_chat_models.FakeListChatModel(responses=["a", "b"]).generate(
        messages, callbacks=[tracer]
    )


def _chat_agenerate(tracer: OpikTracer, messages: List[List[BaseMessage]]) -> None:
    # Unlike a completion LLM's agenerate(), a chat model's runs the start
    # callbacks of all prompts one after another in the caller's context.
    asyncio.run(
        fake_chat_models.FakeListChatModel(responses=["a", "b"]).agenerate(
            messages, callbacks=[tracer]
        )
    )


@pytest.mark.parametrize("call", [_chat_generate, _chat_agenerate])
def test_opik_tracer__several_chat_prompts_in_one_call__each_prompt_logs_its_own_trace(
    fake_backend, call
):
    tracer = OpikTracer()

    call(tracer, [[HumanMessage("p1")], [HumanMessage("p2")]])
    tracer.flush()

    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None

    def chat_input(content: str) -> Dict[str, Any]:
        # The serialized shape depends on the langchain-core version (an `example`
        # field, a generated id or None), so it is taken from the installed one.
        message = {**HumanMessage(content).model_dump(), "id": ANY}
        return {"messages": [[message]]}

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


def _tracked_trace(name: str) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        name=name,
        input={},
        output={"output": name},
        spans=[_tracked_span(name)],
    )


def _tracked_span(name: str) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        name=name,
        input={},
        output={"output": name},
        type="general",
        spans=[],
    )


@opik.track
def unrelated() -> str:
    return "unrelated"


class _ChatFailingOnBoom(fake_chat_models.FakeListChatModel):
    def _call(self, messages: List[BaseMessage], *args: Any, **kwargs: Any) -> str:
        if messages[0].content == "boom":
            raise ValueError("boom")
        return super()._call(messages, *args, **kwargs)


def test_opik_tracer__one_prompt_raises__context_is_left_clean_for_later_calls(
    fake_backend,
):
    tracer = OpikTracer()

    with pytest.raises(ValueError):
        _ChatFailingOnBoom(responses=["a"]).generate(
            [[HumanMessage("boom")], [HumanMessage("p2")]], callbacks=[tracer]
        )

    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None

    fake.FakeListLLM(responses=["z"]).invoke("after", config={"callbacks": [tracer]})
    unrelated()
    tracer.flush()
    opik.flush_tracker()

    traces_by_input = {str(tree.input): tree for tree in fake_backend.trace_trees}
    failed_trace = next(
        tree for tree in fake_backend.trace_trees if tree.error_info is not None
    )
    assert failed_trace.spans[0].error_info is not None
    assert_equal(
        _llm_trace("FakeListLLM", {"prompts": ["after"]}),
        traces_by_input[str({"prompts": ["after"]})],
    )
    assert_equal(_tracked_trace("unrelated"), traces_by_input[str({})])


def test_opik_tracer__several_prompts_inside_chain__prompts_and_later_spans_stay_in_chain_trace(
    fake_backend,
):
    tracer = OpikTracer()
    trace_ids_after_generate: List[Optional[str]] = []

    @opik.track
    def tracked() -> str:
        return "tracked"

    def step(value: str) -> str:
        fake.FakeListLLM(responses=["a", "b"]).generate(
            ["p1", "p2"], callbacks=[tracer]
        )
        trace_data = opik_context.get_current_trace_data()
        trace_ids_after_generate.append(trace_data.id if trace_data else None)
        tracked()
        return value

    RunnableLambda(step).invoke("in", config={"callbacks": [tracer]})
    tracer.flush()
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        name="step",
        input={"input": "in"},
        output={"output": "in"},
        metadata=ANY_DICT,
        spans=[
            _llm_span("FakeListLLM", {"prompts": ["p1"]}),
            _llm_span("FakeListLLM", {"prompts": ["p2"]}),
            _tracked_span("tracked"),
        ],
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
    assert trace_ids_after_generate == [fake_backend.trace_trees[0].id]


class _LLMCallingTracedCode(llms.LLM):
    tracer: Any = None

    @property
    def _llm_type(self) -> str:
        return "calling-traced-code"

    def _call(
        self, prompt: str, stop: Optional[List[str]] = None, **kwargs: Any
    ) -> str:
        fake.FakeListLLM(responses=["inner"]).invoke(
            "nested", config={"callbacks": [self.tracer]}
        )
        unrelated()
        return "outer"


def test_opik_tracer__single_prompt_model_starts_root_run__nested_calls_stay_in_its_trace(
    fake_backend,
):
    tracer = OpikTracer()

    _LLMCallingTracedCode(tracer=tracer).invoke(
        "outer-in", config={"callbacks": [tracer]}
    )
    tracer.flush()
    opik.flush_tracker()

    outer_span = _llm_span("_LLMCallingTracedCode", {"prompts": ["outer-in"]})
    outer_span.spans = [
        _llm_span("FakeListLLM", {"prompts": ["nested"]}),
        _tracked_span("unrelated"),
    ]
    EXPECTED_TRACE_TREE = _llm_trace("_LLMCallingTracedCode", {"prompts": ["outer-in"]})
    EXPECTED_TRACE_TREE.spans = [outer_span]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_opik_tracer__batch_inside_batched_prompt__enclosing_trace_stays_current(
    fake_backend,
):
    # A batched prompt calls tracked code that runs a batch of its own. Detaching
    # the inner batch must keep the trace the tracked span belongs to.
    tracer = OpikTracer()
    trace_ids_seen = []

    @opik.track
    def inner(prompt: str) -> str:
        if prompt == "p1":
            trace_id_before = opik_context.get_current_trace_data().id
            fake.FakeListLLM(responses=["x", "y"]).generate(
                ["n1", "n2"], callbacks=[tracer]
            )
            trace_ids_seen.append(
                (trace_id_before, opik_context.get_current_trace_data().id)
            )
            opik_context.update_current_trace(metadata={"k": "v"})
        return prompt

    class _TrackingLLM(fake.FakeListLLM):
        def _call(self, prompt: str, *args: Any, **kwargs: Any) -> str:
            inner(prompt)
            return super()._call(prompt, *args, **kwargs)

    _TrackingLLM(responses=["a", "b"]).generate(["p1", "p2"], callbacks=[tracer])
    tracer.flush()
    opik.flush_tracker()

    [(trace_id_before, trace_id_after)] = trace_ids_seen
    assert trace_id_after == trace_id_before
    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None
