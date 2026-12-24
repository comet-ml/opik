from typing import List

import pytest
from langchain_core import callbacks, documents, prompts, retrievers, runnables
from langchain_core.language_models import fake

from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.integrations.langchain import opik_tracer

from ...testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)

PARIS_DOCUMENT = documents.Document(
    page_content="Paris is the capital of France.", metadata={"source": "wiki"}
)
EXPECTED_DOCUMENTS_OUTPUT = [
    {
        "id": None,
        "metadata": {"source": "wiki"},
        "page_content": "Paris is the capital of France.",
        "type": "Document",
    }
]


class StaticRetriever(retrievers.BaseRetriever):
    def _get_relevant_documents(
        self,
        query: str,
        *,
        run_manager: callbacks.CallbackManagerForRetrieverRun,
    ) -> List[documents.Document]:
        return [PARIS_DOCUMENT]


class FailingRetriever(retrievers.BaseRetriever):
    def _get_relevant_documents(
        self,
        query: str,
        *,
        run_manager: callbacks.CallbackManagerForRetrieverRun,
    ) -> List[documents.Document]:
        raise ValueError("index unavailable")


def _expected_static_retriever_trace_tree() -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name="StaticRetriever",
        input={"query": "paris"},
        output={"documents": EXPECTED_DOCUMENTS_OUTPUT},
        metadata=ANY_DICT.containing({"created_from": "langchain"}),
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="tool",
                name="StaticRetriever",
                input={"query": "paris"},
                output={"documents": EXPECTED_DOCUMENTS_OUTPUT},
                metadata=ANY_DICT.containing({"created_from": "langchain"}),
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                source="sdk",
            ),
        ],
        source="sdk",
    )


def test_langchain_retriever__invoked_directly__trace_with_retriever_span_created(
    fake_backend,
):
    callback = opik_tracer.OpikTracer()
    StaticRetriever().invoke("paris", config={"callbacks": [callback]})

    callback.flush()

    assert len(fake_backend.trace_trees) == 1
    assert len(callback.created_traces()) == 1
    assert_equal(_expected_static_retriever_trace_tree(), fake_backend.trace_trees[0])


@pytest.mark.asyncio
async def test_langchain_retriever__invoked_with_ainvoke__trace_with_retriever_span_created(
    fake_backend,
):
    callback = opik_tracer.OpikTracer()
    await StaticRetriever().ainvoke("paris", config={"callbacks": [callback]})

    callback.flush()

    assert len(fake_backend.trace_trees) == 1
    assert len(callback.created_traces()) == 1
    assert_equal(_expected_static_retriever_trace_tree(), fake_backend.trace_trees[0])


def test_langchain_retriever__used_in_rag_chain__retriever_span_nested_under_parallel_step(
    fake_backend,
):
    llm = fake.FakeListLLM(responses=["Paris."])
    prompt_template = prompts.PromptTemplate.from_template(
        "Context: {context} Question: {question}"
    )
    chain = (
        {"context": StaticRetriever(), "question": runnables.RunnablePassthrough()}
        | prompt_template
        | llm
    )

    callback = opik_tracer.OpikTracer()
    chain.invoke("paris", config={"callbacks": [callback]})

    callback.flush()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="RunnableSequence",
        input={"input": "paris"},
        output={"output": "Paris."},
        metadata={"created_from": "langchain"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="RunnableParallel<context,question>",
                input={"input": "paris"},
                output={"context": EXPECTED_DOCUMENTS_OUTPUT, "question": "paris"},
                metadata={"created_from": "langchain"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="tool",
                        name="StaticRetriever",
                        input={"query": "paris"},
                        output={"documents": EXPECTED_DOCUMENTS_OUTPUT},
                        metadata=ANY_DICT.containing({"created_from": "langchain"}),
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=OPIK_PROJECT_DEFAULT_NAME,
                        spans=[],
                        source="sdk",
                    ),
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="RunnablePassthrough",
                        input={"input": "paris"},
                        output={"output": "paris"},
                        metadata={"created_from": "langchain"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=OPIK_PROJECT_DEFAULT_NAME,
                        spans=[],
                        source="sdk",
                    ),
                ],
                source="sdk",
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                type="tool",
                name="PromptTemplate",
                input={"context": EXPECTED_DOCUMENTS_OUTPUT, "question": "paris"},
                output=ANY_DICT,
                metadata={"created_from": "langchain"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                source="sdk",
            ),
            SpanModel(
                id=ANY_BUT_NONE,
                type="llm",
                name="FakeListLLM",
                input={"prompts": [ANY_STRING.containing("Question: paris")]},
                output=ANY_DICT,
                metadata=ANY_DICT.containing({"created_from": "langchain"}),
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                spans=[],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_langchain_retriever__retriever_raises__span_and_trace_have_error_info(
    fake_backend,
):
    callback = opik_tracer.OpikTracer()
    with pytest.raises(ValueError):
        FailingRetriever().invoke("paris", config={"callbacks": [callback]})

    callback.flush()

    EXPECTED_ERROR_INFO = {
        "exception_type": "ValueError",
        "message": None,
        "traceback": ANY_STRING.containing("ValueError: index unavailable"),
    }
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="FailingRetriever",
        input={"query": "paris"},
        output=None,
        metadata=ANY_DICT.containing({"created_from": "langchain"}),
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=OPIK_PROJECT_DEFAULT_NAME,
        error_info=EXPECTED_ERROR_INFO,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                type="tool",
                name="FailingRetriever",
                input={"query": "paris"},
                output=None,
                metadata=ANY_DICT.containing({"created_from": "langchain"}),
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=OPIK_PROJECT_DEFAULT_NAME,
                error_info=EXPECTED_ERROR_INFO,
                spans=[],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
