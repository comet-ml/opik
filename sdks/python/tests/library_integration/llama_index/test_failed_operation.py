import httpx
import openai
import pytest
from llama_index.core import Document, MockEmbedding, Settings, VectorStoreIndex
from llama_index.core.callbacks import CallbackManager
from llama_index.core.llms import ChatMessage
from llama_index.llms.openai import OpenAI

import opik
from opik.integrations.llama_index import LlamaIndexCallbackHandler

CHAT_COMPLETION_RESPONSE = {
    "id": "chatcmpl-1",
    "object": "chat.completion",
    "created": 1,
    "model": "gpt-4o-mini-2024-07-18",
    "choices": [
        {
            "index": 0,
            "message": {"role": "assistant", "content": "hello"},
            "finish_reason": "stop",
        }
    ],
    "usage": {"prompt_tokens": 10, "completion_tokens": 2, "total_tokens": 12},
}


def _first_request_rate_limited_llm(callback_manager: CallbackManager) -> OpenAI:
    request_count = 0

    def handle(request: httpx.Request) -> httpx.Response:
        nonlocal request_count
        request_count += 1
        if request_count == 1:
            return httpx.Response(
                429, json={"error": {"message": "rate limited", "type": "rate_limit"}}
            )
        return httpx.Response(200, json=CHAT_COMPLETION_RESPONSE)

    return OpenAI(
        model="gpt-4o-mini",
        api_key="fake-key",
        max_retries=0,
        callback_manager=callback_manager,
        http_client=httpx.Client(transport=httpx.MockTransport(handle)),
        async_http_client=httpx.AsyncClient(transport=httpx.MockTransport(handle)),
    )


@pytest.fixture
def handler():
    handler = LlamaIndexCallbackHandler()
    Settings.callback_manager = CallbackManager([handler])
    yield handler
    Settings.callback_manager = None
    opik.context_storage.get_current_context_instance().clear_all()


@pytest.fixture
def llm(handler):
    return _first_request_rate_limited_llm(Settings.callback_manager)


def _assert_all_spans_ended(span_trees):
    for span_tree in span_trees:
        assert span_tree.end_time is not None, span_tree.name
        _assert_all_spans_ended(span_tree.spans)


def test_llama_index__chat_fails__trace_ends_with_error_and_next_calls_get_own_traces(
    fake_backend, handler, llm
):
    with pytest.raises(openai.RateLimitError):
        llm.chat([ChatMessage(role="user", content="first")])

    assert opik.opik_context.get_current_span_data() is None
    assert handler._pending_root_output_updates == {}

    llm.chat([ChatMessage(role="user", content="second")])

    @opik.track
    def unrelated_function():
        return 1

    unrelated_function()
    opik.flush_tracker()

    trees = fake_backend.trace_trees
    assert len(trees) == 3
    assert trees[0].end_time is not None
    assert trees[0].error_info["exception_type"] == "RateLimitError"
    _assert_all_spans_ended(trees[0].spans)
    assert [span.name for span in trees[0].spans] == ["llm"]


@pytest.mark.asyncio
async def test_llama_index__achat_fails__next_call_gets_own_trace(
    fake_backend, handler, llm
):
    with pytest.raises(openai.RateLimitError):
        await llm.achat([ChatMessage(role="user", content="first")])

    assert opik.opik_context.get_current_span_data() is None

    await llm.achat([ChatMessage(role="user", content="second")])
    opik.flush_tracker()

    trees = fake_backend.trace_trees
    assert len(trees) == 2
    assert trees[0].end_time is not None
    assert trees[0].error_info["exception_type"] == "RateLimitError"


def test_llama_index__query_fails__next_query_gets_own_trace(
    fake_backend, handler, llm
):
    index = VectorStoreIndex.from_documents(
        [Document(text="Opik is an LLM observability tool.")],
        embed_model=MockEmbedding(embed_dim=8),
    )
    query_engine = index.as_query_engine(llm=llm)
    opik.flush_tracker()
    traces_before = len(fake_backend.trace_trees)

    with pytest.raises(openai.RateLimitError):
        query_engine.query("first question")

    assert opik.opik_context.get_current_span_data() is None

    query_engine.query("second question")
    opik.flush_tracker()

    trees = fake_backend.trace_trees[traces_before:]
    assert len(trees) == 2
    assert trees[0].end_time is not None
    assert trees[0].error_info["exception_type"] == "RateLimitError"


def test_llama_index__tracked_function_catches_error__fallback_span_stays_in_tracked_function(
    fake_backend, handler, llm
):
    @opik.track
    def fallback():
        return "fallback"

    @opik.track
    def answer():
        try:
            return llm.chat([ChatMessage(role="user", content="first")])
        except openai.RateLimitError:
            return fallback()

    assert answer() == "fallback"
    opik.flush_tracker()

    trees = fake_backend.trace_trees
    assert len(trees) == 1
    answer_span = trees[0].spans[0]
    assert answer_span.name == "answer"
    assert [span.name for span in answer_span.spans] == ["chat", "fallback"]
    assert answer_span.spans[0].error_info["exception_type"] == "RateLimitError"
    _assert_all_spans_ended(trees[0].spans)


def test_llama_index__inner_operation_fails_and_caller_recovers__trace_keeps_output(
    fake_backend, handler, llm
):
    callback_manager = Settings.callback_manager
    with callback_manager.as_trace("outer"):
        with pytest.raises(openai.RateLimitError):
            with callback_manager.as_trace("inner"):
                llm.chat([ChatMessage(role="user", content="first")])
        llm.chat([ChatMessage(role="user", content="second")])

    assert opik.opik_context.get_current_span_data() is None
    opik.flush_tracker()

    trees = fake_backend.trace_trees
    assert len(trees) == 1
    assert trees[0].end_time is not None
    assert trees[0].error_info is None
    assert trees[0].output is not None
    _assert_all_spans_ended(trees[0].spans)
