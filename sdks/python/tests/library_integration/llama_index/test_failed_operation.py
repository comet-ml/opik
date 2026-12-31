import httpx
import openai
import pytest
from llama_index.core import Document, MockEmbedding, Settings, VectorStoreIndex
from llama_index.core.callbacks import CallbackManager
from llama_index.core.llms import ChatMessage
from llama_index.llms.openai import OpenAI

import opik
from opik.integrations.llama_index import LlamaIndexCallbackHandler
from ... import llm_constants
from ...testlib import (
    ANY,
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_LIST,
    SpanModel,
    TraceModel,
    assert_equal,
)

LLAMA_INDEX_METADATA = ANY_DICT.containing({"created_from": "llama_index"})
RATE_LIMIT_ERROR_INFO = ANY_DICT.containing({"exception_type": "RateLimitError"})
RATE_LIMIT_MESSAGE = "Error code: 429 - rate limited"


def _user_message(text: str) -> ChatMessage:
    return ChatMessage(role="user", content=text)


def _chat_completion_response(answer: str) -> dict:
    return {
        "id": "chatcmpl-1",
        "object": "chat.completion",
        "created": 1,
        "model": llm_constants.OPENAI_GPT_5_LUNA,
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": answer},
                "finish_reason": "stop",
            }
        ],
        "usage": {"prompt_tokens": 10, "completion_tokens": 2, "total_tokens": 12},
    }


def _first_request_rate_limited_llm(callback_manager: CallbackManager) -> OpenAI:
    """Answers request N (N > 1) with "answer N"; request 1 gets a 429."""
    request_count = 0

    def handle(request: httpx.Request) -> httpx.Response:
        nonlocal request_count
        request_count += 1
        if request_count == 1:
            return httpx.Response(
                429, json={"error": {"message": "rate limited", "type": "rate_limit"}}
            )
        return httpx.Response(
            200, json=_chat_completion_response(f"answer {request_count}")
        )

    return OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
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


def _chat_input(text: str) -> dict:
    return {"messages": [_user_message(text).model_dump()]}


def _chat_output(answer: str) -> dict:
    return {
        "output": {
            "role": "assistant",
            "blocks": [{"block_type": "text", "text": answer}],
        }
    }


def _llm_span(text: str, answer: str) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        type="llm",
        name="llm",
        input=_chat_input(text),
        output=_chat_output(answer),
        metadata=LLAMA_INDEX_METADATA,
        usage=ANY,
        model=ANY,
        provider=ANY,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=[],
    )


def _rate_limited_llm_span(text: str) -> SpanModel:
    return SpanModel(
        id=ANY_BUT_NONE,
        type="llm",
        name="llm",
        input=_chat_input(text),
        output={"output": {"exception": RATE_LIMIT_MESSAGE}},
        metadata=LLAMA_INDEX_METADATA,
        usage=ANY,
        model=ANY,
        provider=ANY,
        error_info=RATE_LIMIT_ERROR_INFO,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        spans=[],
    )


def _rate_limited_chat_trace(text: str) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name="chat",
        input=_chat_input(text),
        output=None,
        metadata=LLAMA_INDEX_METADATA,
        error_info=RATE_LIMIT_ERROR_INFO,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[_rate_limited_llm_span(text)],
    )


def _chat_trace(text: str, answer: str) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name="chat",
        input=_chat_input(text),
        output=_chat_output(answer),
        metadata=LLAMA_INDEX_METADATA,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[_llm_span(text, answer)],
    )


def test_llama_index__chat_fails__trace_ends_with_error_and_next_calls_get_own_traces(
    fake_backend, llm
):
    with pytest.raises(openai.RateLimitError):
        llm.chat([_user_message("first")])

    assert opik.opik_context.get_current_span_data() is None

    llm.chat([_user_message("second")])

    @opik.track
    def unrelated_function():
        return 1

    unrelated_function()
    opik.flush_tracker()

    EXPECTED_TRACE_TREES = [
        _rate_limited_chat_trace("first"),
        _chat_trace("second", "answer 2"),
        TraceModel(
            id=ANY_BUT_NONE,
            name="unrelated_function",
            input={},
            output={"output": 1},
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    name="unrelated_function",
                    input={},
                    output={"output": 1},
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    spans=[],
                )
            ],
        ),
    ]
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.asyncio
async def test_llama_index__achat_fails__next_call_gets_own_trace(fake_backend, llm):
    with pytest.raises(openai.RateLimitError):
        await llm.achat([_user_message("first")])

    assert opik.opik_context.get_current_span_data() is None

    await llm.achat([_user_message("second")])
    opik.flush_tracker()

    EXPECTED_TRACE_TREES = [
        _rate_limited_chat_trace("first"),
        _chat_trace("second", "answer 2"),
    ]
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


def test_llama_index__query_fails__next_query_gets_own_trace(fake_backend, llm):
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

    # The retrieve and synthesize span subtrees are not under test here.
    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="query",
            input={"query_str": "first question"},
            output=None,
            metadata=LLAMA_INDEX_METADATA,
            error_info=RATE_LIMIT_ERROR_INFO,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=ANY_LIST,
        ),
        TraceModel(
            id=ANY_BUT_NONE,
            name="query",
            input={"query_str": "second question"},
            output=_chat_output("answer 2"),
            metadata=LLAMA_INDEX_METADATA,
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            spans=ANY_LIST,
        ),
    ]
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees[traces_before:])


def test_llama_index__tracked_function_catches_error__fallback_span_stays_in_tracked_function(
    fake_backend, llm
):
    @opik.track
    def fallback():
        return "fallback"

    @opik.track
    def answer():
        try:
            return llm.chat([_user_message("first")])
        except openai.RateLimitError:
            return fallback()

    assert answer() == "fallback"
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="answer",
        input={},
        output={"output": "fallback"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="answer",
                input={},
                output={"output": "fallback"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="chat",
                        input=_chat_input("first"),
                        output=None,
                        metadata=LLAMA_INDEX_METADATA,
                        error_info=RATE_LIMIT_ERROR_INFO,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[_rate_limited_llm_span("first")],
                    ),
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="fallback",
                        input={},
                        output={"output": "fallback"},
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        spans=[],
                    ),
                ],
            )
        ],
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def _outer_trace(output, llm_spans) -> TraceModel:
    return TraceModel(
        id=ANY_BUT_NONE,
        name="outer",
        input=_chat_input("first"),
        output=output,
        metadata=LLAMA_INDEX_METADATA,
        error_info=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=llm_spans,
    )


def test_llama_index__inner_operation_fails_and_caller_recovers__trace_keeps_output(
    fake_backend, llm
):
    callback_manager = Settings.callback_manager
    with callback_manager.as_trace("outer"):
        with pytest.raises(openai.RateLimitError):
            with callback_manager.as_trace("inner"):
                llm.chat([_user_message("first")])
        llm.chat([_user_message("second")])

    assert opik.opik_context.get_current_span_data() is None
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = _outer_trace(
        output=_chat_output("answer 2"),
        llm_spans=[
            _rate_limited_llm_span("first"),
            _llm_span("second", "answer 2"),
        ],
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_llama_index__inner_operation_fails_and_caller_recovers_with_no_later_event__trace_ends_without_error(
    fake_backend, llm
):
    callback_manager = Settings.callback_manager
    with callback_manager.as_trace("outer"):
        with pytest.raises(openai.RateLimitError):
            with callback_manager.as_trace("inner"):
                llm.chat([_user_message("first")])

    assert opik.opik_context.get_current_span_data() is None
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = _outer_trace(
        output=None, llm_spans=[_rate_limited_llm_span("first")]
    )
    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
