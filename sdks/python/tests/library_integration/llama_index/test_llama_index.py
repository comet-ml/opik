import os
import shutil

import pytest
from llama_index.core import Settings
from llama_index.core.callbacks import CallbackManager

from opik.config import OPIK_PROJECT_DEFAULT_NAME
from opik.types import LLMProvider
from opik.integrations.llama_index import LlamaIndexCallbackHandler
from ... import llm_constants
from ...testlib import (
    ANY_BUT_NONE,
    ANY_STRING,
    ANY_DICT,
    TraceModel,
    assert_equal,
    SpanModel,
)

EXPECTED_LLAMAINDEX_LLM_USAGE = ANY_DICT.containing(
    {
        "completion_tokens": ANY_BUT_NONE,
        "prompt_tokens": ANY_BUT_NONE,
        "total_tokens": ANY_BUT_NONE,
    }
)

EXPECTED_OPENAI_USAGE_LOGGED_FORMAT = {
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
}


@pytest.fixture
def index_documents_directory():
    directory_name = "./data/paul_graham/"

    TEXT = "Before college the two main things I worked on, outside of school, were writing and programming."
    os.makedirs(directory_name, exist_ok=True)
    try:
        with open("./data/paul_graham/paul_graham_essay.txt", "wt") as f:
            f.write(TEXT)

        yield directory_name
    finally:
        shutil.rmtree(directory_name, ignore_errors=True)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        (None, OPIK_PROJECT_DEFAULT_NAME),
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__happyflow(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager

    # This comment refers to Lama Index Core version 0.11.18.
    # Since `Settings` is a Singleton, we need to manually reset the `Transformations` because
    # they might include objects that still refer to the old Callback Manager instead of the current one (above).
    #
    # The error looks like this: when running this parameterized test without this statement, the second test will
    # always fail, no matter what parameters are passed (even if they are the same).
    Settings.transformations = None

    from llama_index.core import VectorStoreIndex, SimpleDirectoryReader
    from llama_index.llms.openai import OpenAI
    from llama_index.embeddings.openai import OpenAIEmbedding

    Settings.llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )
    Settings.embed_model = OpenAIEmbedding(model="text-embedding-3-small")

    documents = SimpleDirectoryReader(index_documents_directory).load_data()
    index = VectorStoreIndex.from_documents(documents)

    query_engine = index.as_query_engine()
    _ = query_engine.query("What did the author do growing up?")

    opik_callback_handler.flush()

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="index_construction",
            input={"documents": ANY_BUT_NONE},
            output=ANY_BUT_NONE,
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=ANY_BUT_NONE,  # too complex spans tree, no check
            source="sdk",
        ),
        TraceModel(
            id=ANY_BUT_NONE,
            name="query",
            input={"query_str": "What did the author do growing up?"},
            output=ANY_BUT_NONE,
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=ANY_BUT_NONE,  # too complex spans tree, no check
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 2
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)

    # check token usage info (now one level less deep due to removed duplicate span)
    llm_response = fake_backend.trace_trees[1].spans[1].spans[3].usage
    assert llm_response == EXPECTED_LLAMAINDEX_LLM_USAGE


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__no_index_construction_logging_happyflow(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    opik_callback_handler = LlamaIndexCallbackHandler(
        project_name=project_name,
        skip_index_construction_trace=True,
    )
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager

    # This comment refers to Lama Index Core version 0.11.18.
    # Since `Settings` is a Singleton, we need to manually reset the `Transformations` because
    # they might include objects that still refer to the old Callback Manager instead of the current one (above).
    #
    # The error looks like this: when running this parameterized test without this statement, the second test will
    # always fail, no matter what parameters are passed (even if they are the same).
    Settings.transformations = None

    from llama_index.core import VectorStoreIndex, SimpleDirectoryReader
    from llama_index.llms.openai import OpenAI
    from llama_index.embeddings.openai import OpenAIEmbedding

    Settings.llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )
    Settings.embed_model = OpenAIEmbedding(model="text-embedding-3-small")

    documents = SimpleDirectoryReader(index_documents_directory).load_data()
    index = VectorStoreIndex.from_documents(documents)

    query_engine = index.as_query_engine()
    _ = query_engine.query("What did the author do growing up?")

    opik_callback_handler.flush()

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="query",
            input={"query_str": "What did the author do growing up?"},
            output=ANY_BUT_NONE,
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=ANY_BUT_NONE,  # too complex spans tree, no check
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)

    # check token usage info (now one level less deep due to removed duplicate span)
    llm_response = fake_backend.trace_trees[0].spans[1].spans[3].usage
    assert llm_response == EXPECTED_LLAMAINDEX_LLM_USAGE


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index_chat__happyflow(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager

    # This comment refers to Lama Index Core version 0.11.18.
    # Since `Settings` is a Singleton, we need to manually reset the `Transformations` because
    # they might include objects that still refer to the old Callback Manager instead of the current one (above).
    #
    # The error looks like this: when running this parameterized test without this statement, the second test will
    # always fail, no matter what parameters are passed (even if they are the same).
    Settings.transformations = None

    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )
    messages = [
        ChatMessage(
            role="system", content="You are a pirate with a colorful personality."
        ),
        ChatMessage(
            role="user", content="What is your name? Answer with a single word"
        ),
    ]

    _ = llm.chat(messages)

    opik_callback_handler.flush()

    # This is ideal expected output but in tests, the output is still using
    # LlamaIndex types
    # EXPECTED_OUTPUT = {"output": {"role": "assistant", "blocks": [{"block_type": "text", "text": resp}]}}

    expected_messages = [message.model_dump() for message in messages]

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages},
            output={"output": ANY_BUT_NONE},
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=EXPECTED_OPENAI_USAGE_LOGGED_FORMAT,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name=expected_project_name,
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index_stream_chat__happyflow(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager

    # This comment refers to Lama Index Core version 0.11.18.
    # Since `Settings` is a Singleton, we need to manually reset the `Transformations` because
    # they might include objects that still refer to the old Callback Manager instead of the current one (above).
    #
    # The error looks like this: when running this parameterized test without this statement, the second test will
    # always fail, no matter what parameters are passed (even if they are the same).
    Settings.transformations = None

    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    # Configure OpenAI LLM with stream_options to include usage information
    llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        additional_kwargs={"stream_options": {"include_usage": True}},
    )
    messages = [
        ChatMessage(
            role="system", content="You are a pirate with a colorful personality."
        ),
        ChatMessage(
            role="user", content="What is your name? Answer with a single word"
        ),
    ]

    final_resp = ""
    resp = llm.stream_chat(messages)
    for r in resp:
        print(r.delta, end="")
        final_resp += r.delta

    opik_callback_handler.flush()

    # This is ideal expected output but in tests, the output is still using
    # LlamaIndex types
    # EXPECTED_OUTPUT = {"output": {"role": "assistant", "blocks": [{"block_type": "text", "text": final_resp}]}}

    expected_messages = [message.model_dump() for message in messages]

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages},
            output={"output": ANY_BUT_NONE},  # Streaming traces now capture output
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=ANY_BUT_NONE,  # Usage is now tracked with stream_options
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name=expected_project_name,
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
@pytest.mark.asyncio
async def test_llama_index_async_chat__happyflow(
    ensure_openai_configured,
    fake_backend,
    project_name,
    expected_project_name,
):
    """Test async chat operation creates correct trace and spans"""
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager
    Settings.transformations = None

    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )
    messages = [
        ChatMessage(
            role="system", content="You are a pirate with a colorful personality."
        ),
        ChatMessage(
            role="user", content="What is your name? Answer with a single word"
        ),
    ]

    _ = await llm.achat(messages)

    opik_callback_handler.flush()

    expected_messages = [message.model_dump() for message in messages]

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages},
            output={"output": ANY_BUT_NONE},
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=ANY_BUT_NONE,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name=expected_project_name,
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
@pytest.mark.asyncio
async def test_llama_index_async_stream_chat__happyflow(
    ensure_openai_configured,
    fake_backend,
    project_name,
    expected_project_name,
):
    """Test async streaming chat operation creates correct trace and spans"""
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager
    Settings.transformations = None

    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    # Configure OpenAI LLM with stream_options to include usage information
    llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        additional_kwargs={"stream_options": {"include_usage": True}},
    )
    messages = [
        ChatMessage(
            role="system", content="You are a pirate with a colorful personality."
        ),
        ChatMessage(
            role="user", content="What is your name? Answer with a single word"
        ),
    ]

    final_resp = ""
    resp = await llm.astream_chat(messages)
    async for r in resp:
        final_resp += r.delta

    opik_callback_handler.flush()

    expected_messages = [message.model_dump() for message in messages]

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages},
            output={
                "output": ANY_BUT_NONE
            },  # Async streaming traces now capture output
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=expected_project_name,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=ANY_BUT_NONE,  # Usage is now tracked with stream_options
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name=expected_project_name,
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__used_inside_tracked_function__attached_to_existing_trace(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    """Test that LlamaIndex callback respects existing trace context from @opik.track decorator"""
    import opik
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    @opik.track(project_name=project_name)
    def process_with_llama_index():
        opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
        opik_callback_manager = CallbackManager([opik_callback_handler])
        Settings.callback_manager = opik_callback_manager
        Settings.transformations = None

        llm = OpenAI(
            model=llm_constants.OPENAI_GPT_5_LUNA,
            reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        )
        messages = [
            ChatMessage(
                role="system", content="You are a pirate with a colorful personality."
            ),
            ChatMessage(
                role="user", content="What is your name? Answer with a single word"
            ),
        ]

        resp = llm.chat(messages)
        opik_callback_handler.flush()
        return resp

    _ = process_with_llama_index()

    opik.flush_tracker()

    messages = [
        ChatMessage(
            role="system", content="You are a pirate with a colorful personality."
        ),
        ChatMessage(
            role="user", content="What is your name? Answer with a single word"
        ),
    ]
    expected_messages = [message.model_dump() for message in messages]

    # Should have 1 trace (from @opik.track), with the LlamaIndex spans nested inside
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="process_with_llama_index",
        input=ANY_BUT_NONE,
        output=ANY_BUT_NONE,
        tags=None,
        metadata=None,  # @opik.track doesn't set metadata
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="process_with_llama_index",
                input=ANY_BUT_NONE,
                output=ANY_BUT_NONE,
                tags=None,
                metadata=None,  # @opik.track doesn't set metadata
                type="general",
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    # LlamaIndex wrapper span (created because external trace exists)
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="chat",
                        input={"messages": expected_messages},
                        output={"output": ANY_BUT_NONE},
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[
                            # LLM span nested inside the wrapper span
                            SpanModel(
                                id=ANY_BUT_NONE,
                                type="llm",
                                name="llm",
                                input={"messages": expected_messages},
                                output={"output": ANY_BUT_NONE},
                                tags=None,
                                metadata=ANY_DICT.containing(
                                    {"created_from": "llama_index"}
                                ),
                                usage=ANY_BUT_NONE,  # Usage populated for non-streaming calls
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                project_name=expected_project_name,
                                spans=[],
                                model=ANY_STRING.starting_with(
                                    llm_constants.OPENAI_GPT_5_LUNA
                                ),
                                provider=LLMProvider.OPENAI,
                                source="sdk",
                            )
                        ],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])

    # Verify LlamaIndex spans are nested inside the tracked function span
    tracked_function_span = fake_backend.trace_trees[0].spans[0]
    assert len(tracked_function_span.spans) >= 1  # At least one LlamaIndex span exists


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__used_inside_tracked_function_with_existing_span__attached_to_existing_span(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    """Test that LlamaIndex callback respects existing span context"""
    import opik
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    @opik.track(project_name=project_name)
    def outer_function():
        @opik.track(name="inner_span", project_name=project_name)
        def inner_function():
            opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
            opik_callback_manager = CallbackManager([opik_callback_handler])
            Settings.callback_manager = opik_callback_manager
            Settings.transformations = None

            llm = OpenAI(
                model=llm_constants.OPENAI_GPT_5_LUNA,
                reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
            )
            messages = [
                ChatMessage(role="user", content="Say hello"),
            ]

            resp = llm.chat(messages)
            opik_callback_handler.flush()
            return resp

        return inner_function()

    _ = outer_function()

    opik.flush_tracker()

    messages = [
        ChatMessage(role="user", content="Say hello"),
    ]
    expected_messages = [message.model_dump() for message in messages]

    # Should have 1 trace with nested structure
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="outer_function",
        input=ANY_BUT_NONE,
        output=ANY_BUT_NONE,
        tags=None,
        metadata=None,  # @opik.track doesn't set metadata
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="outer_function",
                input=ANY_BUT_NONE,
                output=ANY_BUT_NONE,
                tags=None,
                metadata=None,  # @opik.track doesn't set metadata
                type="general",
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        name="inner_span",
                        input=ANY_BUT_NONE,
                        output=ANY_BUT_NONE,
                        tags=None,
                        metadata=None,  # @opik.track doesn't set metadata
                        type="general",
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[
                            # LlamaIndex wrapper span (created because external trace exists)
                            SpanModel(
                                id=ANY_BUT_NONE,
                                type="general",
                                name="chat",
                                input={"messages": expected_messages},
                                output={"output": ANY_BUT_NONE},
                                tags=None,
                                metadata=ANY_DICT.containing(
                                    {"created_from": "llama_index"}
                                ),
                                usage=None,
                                start_time=ANY_BUT_NONE,
                                end_time=ANY_BUT_NONE,
                                project_name=expected_project_name,
                                spans=[
                                    # LLM span nested inside the wrapper span
                                    SpanModel(
                                        id=ANY_BUT_NONE,
                                        type="llm",
                                        name="llm",
                                        input={"messages": expected_messages},
                                        output={"output": ANY_BUT_NONE},
                                        tags=None,
                                        metadata=ANY_DICT.containing(
                                            {"created_from": "llama_index"}
                                        ),
                                        usage=ANY_BUT_NONE,  # Usage populated for non-streaming calls
                                        start_time=ANY_BUT_NONE,
                                        end_time=ANY_BUT_NONE,
                                        project_name=expected_project_name,
                                        spans=[],
                                        model=ANY_STRING.starting_with(
                                            llm_constants.OPENAI_GPT_5_LUNA
                                        ),
                                        provider=LLMProvider.OPENAI,
                                        source="sdk",
                                    )
                                ],
                                source="sdk",
                            )
                        ],
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_llama_index__callback_reused_multiple_times__creates_separate_traces(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
):
    """Test that the same callback handler can be reused and creates separate traces"""
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    opik_callback_handler = LlamaIndexCallbackHandler(
        project_name="llama-index-integration-test"
    )
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager
    Settings.transformations = None

    llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )

    # First call
    messages1 = [ChatMessage(role="user", content="Say one")]
    _ = llm.chat(messages1)

    # Second call
    messages2 = [ChatMessage(role="user", content="Say two")]
    _ = llm.chat(messages2)

    opik_callback_handler.flush()

    expected_messages1 = [message.model_dump() for message in messages1]
    expected_messages2 = [message.model_dump() for message in messages2]

    # Should have 2 separate traces
    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages1},
            output=ANY_BUT_NONE,  # Chat calls have output
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name="llama-index-integration-test",
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages1},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=ANY_BUT_NONE,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name="llama-index-integration-test",
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
        TraceModel(
            id=ANY_BUT_NONE,
            name="chat",
            input={"messages": expected_messages2},
            output=ANY_BUT_NONE,  # Chat calls have output
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name="llama-index-integration-test",
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input={"messages": expected_messages2},
                    output={"output": ANY_BUT_NONE},
                    tags=None,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=ANY_BUT_NONE,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name="llama-index-integration-test",
                    spans=[],
                    model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                    provider=LLMProvider.OPENAI,
                    source="sdk",
                )
            ],
            source="sdk",
        ),
    ]

    assert len(fake_backend.trace_trees) == 2
    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__used_with_start_as_current_trace__attached_to_external_trace(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    """Test that LlamaIndex callback respects external trace created with start_as_current_trace()"""
    import opik
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    # Create external trace using start_as_current_trace context manager
    with opik.start_as_current_trace(
        name="external_trace",
        project_name=project_name,
    ):
        opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
        opik_callback_manager = CallbackManager([opik_callback_handler])
        Settings.callback_manager = opik_callback_manager
        Settings.transformations = None

        llm = OpenAI(
            model=llm_constants.OPENAI_GPT_5_LUNA,
            reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        )
        messages = [
            ChatMessage(role="user", content="Say hello"),
        ]

        _ = llm.chat(messages)
        opik_callback_handler.flush()

    opik.flush_tracker()

    expected_messages = [message.model_dump() for message in messages]

    # Should have 1 trace (the external one) with LlamaIndex wrapper span and LLM span
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="external_trace",
        input=None,  # External trace doesn't capture input automatically
        output=None,  # External trace doesn't capture output automatically
        tags=None,
        metadata=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            # LlamaIndex wrapper span (created because external trace exists)
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="chat",
                input={"messages": expected_messages},
                output={"output": ANY_BUT_NONE},
                tags=None,
                metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    # LLM span nested inside the wrapper span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="llm",
                        name="llm",
                        input={"messages": expected_messages},
                        output={"output": ANY_BUT_NONE},
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                        provider=LLMProvider.OPENAI,
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
@pytest.mark.asyncio
async def test_llama_index_async__used_with_start_as_current_trace__attached_to_external_trace(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    """Test that async LlamaIndex operations respect external trace created with start_as_current_trace()"""
    import opik
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    # Create external trace using start_as_current_trace context manager
    with opik.start_as_current_trace(
        name="async_external_trace",
        project_name=project_name,
    ):
        opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
        opik_callback_manager = CallbackManager([opik_callback_handler])
        Settings.callback_manager = opik_callback_manager
        Settings.transformations = None

        llm = OpenAI(
            model=llm_constants.OPENAI_GPT_5_LUNA,
            reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        )
        messages = [
            ChatMessage(role="user", content="Say hello in 3 words"),
        ]

        _ = await llm.achat(messages)
        opik_callback_handler.flush()

    opik.flush_tracker()

    expected_messages = [message.model_dump() for message in messages]

    # Should have 1 trace (the external one) with LlamaIndex wrapper span and LLM span
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="async_external_trace",
        input=None,  # External trace doesn't capture input automatically
        output=None,  # External trace doesn't capture output automatically
        tags=None,
        metadata=None,
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            # LlamaIndex wrapper span (created because external trace exists)
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="chat",
                input={"messages": expected_messages},
                output={"output": ANY_BUT_NONE},
                tags=None,
                metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    # LLM span nested inside the wrapper span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="llm",
                        name="llm",
                        input={"messages": expected_messages},
                        output={"output": ANY_BUT_NONE},
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                        provider=LLMProvider.OPENAI,
                        source="sdk",
                    )
                ],
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__query_engine_with_complex_spans__creates_embedding_retrieval_and_llm_spans(
    ensure_openai_configured,
    fake_backend,
    index_documents_directory,
    project_name,
    expected_project_name,
):
    """Test that LlamaIndex query engine creates embedding, retrieval, and LLM spans"""
    from llama_index.core import VectorStoreIndex, SimpleDirectoryReader
    from llama_index.llms.openai import OpenAI
    from llama_index.embeddings.openai import OpenAIEmbedding

    opik_callback_handler = LlamaIndexCallbackHandler(
        project_name=project_name,
        skip_index_construction_trace=True,  # Skip index construction to focus on query trace
    )
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager

    # Use OpenAI for both LLM and embeddings
    Settings.llm = OpenAI(
        model=llm_constants.OPENAI_GPT_5_LUNA,
        reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
    )
    Settings.embed_model = OpenAIEmbedding(model="text-embedding-3-small")

    # Load documents and create index
    documents = SimpleDirectoryReader(index_documents_directory).load_data()
    index = VectorStoreIndex.from_documents(documents)

    # Create query engine and query it
    query_engine = index.as_query_engine()
    _ = query_engine.query("What did the author do growing up?")

    opik_callback_handler.flush()

    # Should have 1 trace for the query operation with complex span structure
    # LlamaIndex creates a hierarchy: query -> retrieve (with embedding) + synthesize (with chunking, templating, llm)
    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="query",
        input=ANY_BUT_NONE,
        output=ANY_BUT_NONE,
        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        project_name=expected_project_name,
        spans=[
            # Retrieve span with nested embedding
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="retrieve",
                input=ANY_BUT_NONE,  # Retrieve has query_str input
                output=ANY_BUT_NONE,
                tags=None,
                metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="embedding",
                        input=None,
                        output=ANY_BUT_NONE,
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        source="sdk",
                    )
                ],
                source="sdk",
            ),
            # Synthesize span with nested processing spans
            SpanModel(
                id=ANY_BUT_NONE,
                type="general",
                name="synthesize",
                input=ANY_BUT_NONE,  # Synthesize has query input
                output=ANY_BUT_NONE,
                tags=None,
                metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                usage=None,
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                project_name=expected_project_name,
                spans=[
                    # Chunking span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="chunking",
                        input=ANY_BUT_NONE,
                        output=ANY_BUT_NONE,
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        source="sdk",
                    ),
                    # Another chunking span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="chunking",
                        input=ANY_BUT_NONE,
                        output=ANY_BUT_NONE,
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        source="sdk",
                    ),
                    # Templating span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="general",
                        name="templating",
                        input=ANY_BUT_NONE,
                        output=None,  # Templating span may not have output
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=None,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        source="sdk",
                    ),
                    # LLM span
                    SpanModel(
                        id=ANY_BUT_NONE,
                        type="llm",
                        name="llm",
                        input=ANY_BUT_NONE,
                        output=ANY_BUT_NONE,
                        tags=None,
                        metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                        usage=ANY_BUT_NONE,
                        start_time=ANY_BUT_NONE,
                        end_time=ANY_BUT_NONE,
                        project_name=expected_project_name,
                        spans=[],
                        model=ANY_STRING.starting_with(llm_constants.OPENAI_GPT_5_LUNA),
                        provider=LLMProvider.OPENAI,
                        source="sdk",
                    ),
                ],
                source="sdk",
            ),
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


@pytest.mark.parametrize(
    "project_name, expected_project_name",
    [
        ("llama-index-integration-test", "llama-index-integration-test"),
    ],
)
def test_llama_index__concurrent_pipelines__thread_safe(
    ensure_openai_configured,
    fake_backend,
    project_name,
    expected_project_name,
):
    """Test that callback handler is thread-safe when reused by concurrent pipelines"""
    import concurrent.futures
    from llama_index.llms.openai import OpenAI
    from llama_index.core.llms import ChatMessage

    # Single shared callback handler
    opik_callback_handler = LlamaIndexCallbackHandler(project_name=project_name)
    opik_callback_manager = CallbackManager([opik_callback_handler])
    Settings.callback_manager = opik_callback_manager
    Settings.transformations = None

    def run_pipeline(pipeline_id: int):
        """Run a LlamaIndex pipeline with unique messages"""
        llm = OpenAI(
            model=llm_constants.OPENAI_GPT_5_LUNA,
            reasoning_effort=llm_constants.OPENAI_REASONING_EFFORT,
        )
        messages = [
            ChatMessage(role="user", content=f"Say pipeline {pipeline_id} in one word"),
        ]
        response = llm.chat(messages)
        return pipeline_id, response.message.content

    # Run 3 pipelines concurrently
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
        futures = [executor.submit(run_pipeline, i) for i in range(3)]
        _ = [f.result() for f in concurrent.futures.as_completed(futures)]

    opik_callback_handler.flush()

    # Should have 3 separate traces, one for each pipeline
    assert len(fake_backend.trace_trees) == 3

    # Each trace should be properly formed with its own spans
    for trace_tree in fake_backend.trace_trees:
        assert trace_tree.name == "chat"
        assert trace_tree.project_name == expected_project_name
        assert len(trace_tree.spans) == 1  # One LLM span
        assert trace_tree.spans[0].name == "llm"
        assert trace_tree.spans[0].type == "llm"

    # Verify all traces have different IDs (no collision)
    trace_ids = {tree.id for tree in fake_backend.trace_trees}
    assert len(trace_ids) == 3


def _patch_llama_settings(monkeypatch, callback_handler, llm=None, embed_model=None):
    monkeypatch.setattr(
        Settings, "_callback_manager", CallbackManager([callback_handler])
    )
    monkeypatch.setattr(Settings, "_transformations", None)
    if llm is not None:
        monkeypatch.setattr(Settings, "_llm", llm)
    if embed_model is not None:
        monkeypatch.setattr(Settings, "_embed_model", embed_model)


def _assert_event_outputs_released(handler):
    assert handler._map_event_id_to_output == {}
    assert handler._map_root_id_to_event_ids == {}


@pytest.mark.parametrize("skip_index_construction_trace", [False, True])
def test_llama_index__repeated_queries__event_outputs_are_released(
    fake_backend, monkeypatch, skip_index_construction_trace
):
    """A long-lived handler keeps an event's output only until its trace ends."""
    from llama_index.core import Document, VectorStoreIndex
    from llama_index.core.embeddings import MockEmbedding
    from llama_index.core.llms import MockLLM

    opik_callback_handler = LlamaIndexCallbackHandler(
        skip_index_construction_trace=skip_index_construction_trace
    )
    _patch_llama_settings(
        monkeypatch,
        opik_callback_handler,
        llm=MockLLM(max_tokens=4),
        embed_model=MockEmbedding(embed_dim=8),
    )

    index = VectorStoreIndex.from_documents([Document(text="Paul Graham essays.")])
    query_engine = index.as_query_engine()
    responses = [query_engine.query(f"Question {i}?") for i in range(3)]

    opik_callback_handler.flush()

    query_traces = [t for t in fake_backend.trace_trees if t.name == "query"]
    assert len(query_traces) == 3
    for trace_tree, response in zip(query_traces, responses):
        assert trace_tree.output == {"output": ANY_BUT_NONE}
        assert str(response) in str(trace_tree.output)

    _assert_event_outputs_released(opik_callback_handler)


def test_llama_index__trace_without_events__root_is_released(fake_backend, monkeypatch):
    opik_callback_handler = LlamaIndexCallbackHandler()
    _patch_llama_settings(monkeypatch, opik_callback_handler)

    for _ in range(3):
        with Settings.callback_manager.as_trace("query"):
            pass

    opik_callback_handler.flush()

    _assert_event_outputs_released(opik_callback_handler)


def _create_existing_vector_store():
    from llama_index.core.vector_stores.types import BasePydanticVectorStore

    class _ExistingStore(BasePydanticVectorStore):
        stores_text: bool = True

        @property
        def client(self):
            return None

        def add(self, nodes, **kwargs):
            return []

        def delete(self, ref_doc_id, **kwargs):
            pass

        def query(self, query, **kwargs):
            raise NotImplementedError

    return _ExistingStore()


@pytest.mark.parametrize("trace_map", [{}, None])
def test_llama_index__end_trace_with_empty_trace_map_without_active_root__is_noop(
    fake_backend, trace_map
):
    opik_callback_handler = LlamaIndexCallbackHandler()
    opik_callback_handler.end_trace(trace_id="index_construction", trace_map=trace_map)
    opik_callback_handler.flush()

    assert fake_backend.trace_trees == []
    _assert_event_outputs_released(opik_callback_handler)


def test_llama_index__from_vector_store__ends_trace_and_subsequent_track_starts_fresh(
    fake_backend, monkeypatch
):
    import opik
    from opik import opik_context
    from llama_index.core import MockEmbedding, VectorStoreIndex
    from opik.integrations.llama_index import callback as llama_index_callback

    opik_callback_handler = LlamaIndexCallbackHandler()
    _patch_llama_settings(monkeypatch, opik_callback_handler)

    VectorStoreIndex.from_vector_store(
        _create_existing_vector_store(), embed_model=MockEmbedding(embed_dim=4)
    )

    assert llama_index_callback._llama_root.get() is None
    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None

    @opik.track
    def answer(question):
        trace = opik_context.get_current_trace_data()
        return trace.name, trace.id

    first_name, first_id = answer("q1")
    second_name, second_id = answer("q2")

    opik.flush_tracker()

    assert first_name == "answer"
    assert second_name == "answer"
    assert first_id != second_id

    assert [t.name for t in fake_backend.trace_trees] == [
        "index_construction",
        "answer",
        "answer",
    ]
    index_trace = fake_backend.trace_trees[0]
    assert index_trace.end_time is not None
    assert index_trace.spans == []
    _assert_event_outputs_released(opik_callback_handler)


def test_llama_index__from_vector_store_inside_tracked_function__ends_span_and_restores_parent(
    fake_backend, monkeypatch
):
    import opik
    from opik import opik_context
    from llama_index.core import MockEmbedding, VectorStoreIndex
    from opik.integrations.llama_index import callback as llama_index_callback

    opik_callback_handler = LlamaIndexCallbackHandler()
    _patch_llama_settings(monkeypatch, opik_callback_handler)

    @opik.track
    def answer(question):
        span = opik_context.get_current_span_data()
        return span.name

    @opik.track
    def outer():
        VectorStoreIndex.from_vector_store(
            _create_existing_vector_store(), embed_model=MockEmbedding(embed_dim=4)
        )
        assert llama_index_callback._llama_root.get() is None
        span_after_load = opik_context.get_current_span_data()
        answer_name = answer("q1")
        return span_after_load.name, answer_name

    span_name_after_load, answer_name = outer()
    opik.flush_tracker()

    assert span_name_after_load == "outer"
    assert answer_name == "answer"

    assert len(fake_backend.trace_trees) == 1
    outer_trace = fake_backend.trace_trees[0]
    assert outer_trace.name == "outer"
    assert len(outer_trace.spans) == 1
    outer_span = outer_trace.spans[0]
    assert [s.name for s in outer_span.spans] == ["index_construction", "answer"]
    index_span = outer_span.spans[0]
    assert index_span.end_time is not None
    assert index_span.spans == []
    _assert_event_outputs_released(opik_callback_handler)


def test_llama_index__stream_chat__event_outputs_are_released(
    fake_backend, monkeypatch
):
    """A streamed call ends its last event after end_trace; that output is not kept."""
    from llama_index.core.llms import ChatMessage, MockLLM

    opik_callback_handler = LlamaIndexCallbackHandler()
    _patch_llama_settings(monkeypatch, opik_callback_handler, llm=MockLLM(max_tokens=4))

    for i in range(3):
        stream = Settings.llm.stream_chat([ChatMessage(role="user", content=f"Hi {i}")])
        _ = list(stream)

    opik_callback_handler.flush()

    assert len(fake_backend.trace_trees) == 3
    for trace_tree in fake_backend.trace_trees:
        assert trace_tree.output == {"output": ANY_BUT_NONE}
        assert trace_tree.output == {
            "output": ANY_DICT.containing({"text": "text text text"})
        }

    assert opik_callback_handler._pending_root_output_updates == {}
    _assert_event_outputs_released(opik_callback_handler)


@pytest.mark.asyncio
async def test_llama_index__simple_chat_engine_astream_chat__event_outputs_are_released(
    fake_backend, monkeypatch
):
    """The engine writes the answer to the chat history in a task created inside the
    trace; its LLM event ends after the trace, with the ended root in its context."""
    from llama_index.core.chat_engine import SimpleChatEngine
    from llama_index.core.llms import MockLLM

    opik_callback_handler = LlamaIndexCallbackHandler()
    _patch_llama_settings(monkeypatch, opik_callback_handler)
    llm = MockLLM(max_tokens=4, callback_manager=Settings.callback_manager)

    engine = SimpleChatEngine.from_defaults(llm=llm)
    for i in range(5):
        response = await engine.astream_chat(f"Hi {i}")
        history_task = response.awrite_response_to_history_task
        async for _ in response.async_response_gen():
            pass
        await history_task

    opik_callback_handler.flush()

    assert len(fake_backend.trace_trees) == 5
    for trace_tree in fake_backend.trace_trees:
        assert trace_tree.output == {"output": ANY_BUT_NONE}
        assert "text" in str(trace_tree.output)
    assert opik_callback_handler._pending_root_output_updates == {}
    _assert_event_outputs_released(opik_callback_handler)


def test_llama_index__settings_llm_cannot_be_resolved__user_call_succeeds(
    fake_backend, monkeypatch
):
    from llama_index.core.llms import ChatMessage, MockLLM

    def _raise_resolve_error(*args, **kwargs):
        raise ImportError("llama-index-llms-openai package not found")

    monkeypatch.setattr(Settings, "_llm", None)
    monkeypatch.setattr("llama_index.core.settings.resolve_llm", _raise_resolve_error)

    opik_callback_handler = LlamaIndexCallbackHandler()
    llm = MockLLM(callback_manager=CallbackManager([opik_callback_handler]))

    response = llm.chat([ChatMessage(role="user", content="hi")])

    opik_callback_handler.flush()

    assert "hi" in response.message.content
    assert len(fake_backend.trace_trees) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.type == "llm"
    assert llm_span.usage is None


def test_llama_index__chunking_event__payload_left_intact_and_chunk_count_logged(
    fake_backend,
):
    from llama_index.core import Document
    from llama_index.core.callbacks import CBEventType, LlamaDebugHandler
    from llama_index.core.node_parser import SentenceSplitter

    debug_handler = LlamaDebugHandler()
    opik_callback_handler = LlamaIndexCallbackHandler()
    callback_manager = CallbackManager([debug_handler, opik_callback_handler])
    splitter = SentenceSplitter(
        chunk_size=50, chunk_overlap=0, callback_manager=callback_manager
    )

    with callback_manager.as_trace("split"):
        nodes = splitter.get_nodes_from_documents([Document(text="Hello world. " * 30)])

    opik_callback_handler.flush()

    chunking_end_event = debug_handler.get_event_pairs(CBEventType.CHUNKING)[0][1]
    assert len(chunking_end_event.payload["chunks"]) == len(nodes)

    chunking_spans = [
        span
        for trace_tree in fake_backend.trace_trees
        for node_parsing_span in trace_tree.spans
        for span in node_parsing_span.spans
        if span.name == "chunking"
    ]
    assert len(chunking_spans) == 1
    assert chunking_spans[0].output == {"output": {"num_chunks": len(nodes)}}


_OLLAMA_RAW_RESPONSE = {
    "model": llm_constants.OLLAMA_LLAMA,
    "done": True,
    "done_reason": "stop",
    "prompt_eval_count": 30,
    "eval_count": 4,
    "message": {"role": "assistant", "content": "Hello there!"},
}

_OLLAMA_USAGE = {
    "prompt_tokens": 30,
    "completion_tokens": 4,
    "total_tokens": 34,
    "original_usage.prompt_eval_count": 30,
    "original_usage.eval_count": 4,
}


def _fake_ollama_llm(
    callback_manager, raw=_OLLAMA_RAW_RESPONSE, class_name="Ollama_llm"
):
    # Stands in for `llama_index.llms.ollama.Ollama`: same `class_name()`,
    # Ollama's response as a dict in `raw`, and `complete()` running `chat()`,
    # as the real class does.
    from llama_index.core.base.llms.generic_utils import (
        chat_to_completion_decorator,
        stream_chat_to_completion_decorator,
    )
    from llama_index.core.base.llms.types import (
        ChatMessage,
        ChatResponse,
        LLMMetadata,
    )
    from llama_index.core.llms import CustomLLM
    from llama_index.core.llms.callbacks import (
        llm_chat_callback,
        llm_completion_callback,
    )

    def _response(delta=None):
        return ChatResponse(
            message=ChatMessage(role="assistant", content="Hello there!"),
            raw=dict(raw),
            delta=delta,
        )

    class FakeOllama(CustomLLM):
        @classmethod
        def class_name(cls):
            return class_name

        @property
        def metadata(self):
            return LLMMetadata(is_chat_model=True)

        @llm_chat_callback()
        def chat(self, messages, **kwargs):
            return _response()

        @llm_chat_callback()
        def stream_chat(self, messages, **kwargs):
            def gen():
                yield _response(delta="Hello there!")

            return gen()

        @llm_chat_callback()
        async def achat(self, messages, **kwargs):
            return _response()

        @llm_chat_callback()
        async def astream_chat(self, messages, **kwargs):
            async def gen():
                yield _response(delta="Hello there!")

            return gen()

        @llm_completion_callback()
        def complete(self, prompt, formatted=False, **kwargs):
            return chat_to_completion_decorator(self.chat)(prompt, **kwargs)

        @llm_completion_callback()
        def stream_complete(self, prompt, formatted=False, **kwargs):
            return stream_chat_to_completion_decorator(self.stream_chat)(
                prompt, **kwargs
            )

    return FakeOllama(callback_manager=callback_manager)


def _assert_llm_span(fake_backend, model, provider, usage):
    assert len(fake_backend.trace_trees) == 1
    assert len(fake_backend.trace_trees[0].spans) == 1
    llm_span = fake_backend.trace_trees[0].spans[0]
    assert llm_span.type == "llm"
    assert llm_span.model == model
    assert llm_span.provider == provider
    assert llm_span.usage == usage


@pytest.mark.parametrize("streaming", [False, True])
@pytest.mark.parametrize(
    "class_name, raw, settings_llm_is_openai, expected_model, expected_provider, expected_usage",
    [
        pytest.param(
            "Ollama_llm",
            _OLLAMA_RAW_RESPONSE,
            False,
            llm_constants.OLLAMA_LLAMA,
            LLMProvider.OLLAMA,
            _OLLAMA_USAGE,
            id="ollama",
        ),
        pytest.param(
            "Ollama_llm",
            _OLLAMA_RAW_RESPONSE,
            True,
            llm_constants.OLLAMA_LLAMA,
            LLMProvider.OLLAMA,
            _OLLAMA_USAGE,
            id="ollama-while-settings-llm-is-openai",
        ),
        pytest.param(
            "Ollama_llm",
            {
                "model": llm_constants.OLLAMA_LLAMA,
                "message": {"role": "assistant", "content": "Hello there!"},
            },
            False,
            llm_constants.OLLAMA_LLAMA,
            LLMProvider.OLLAMA,
            None,
            id="ollama-raw-without-counters",
        ),
        pytest.param(
            "custom_llm",
            _OLLAMA_RAW_RESPONSE,
            False,
            None,
            None,
            None,
            id="other-llm-with-ollama-shaped-raw",
        ),
    ],
)
def test_llama_index__ollama_llm_chat__model_provider_and_usage_logged(
    fake_backend,
    monkeypatch,
    streaming,
    class_name,
    raw,
    settings_llm_is_openai,
    expected_model,
    expected_provider,
    expected_usage,
):
    from llama_index.core.llms import ChatMessage

    opik_callback_handler = LlamaIndexCallbackHandler()
    if settings_llm_is_openai:
        from llama_index.llms.openai import OpenAI

        _patch_llama_settings(
            monkeypatch, opik_callback_handler, llm=OpenAI(api_key="fake-key")
        )
    llm = _fake_ollama_llm(
        CallbackManager([opik_callback_handler]), raw=raw, class_name=class_name
    )
    messages = [ChatMessage(role="user", content="hi")]

    if streaming:
        list(llm.stream_chat(messages))
    else:
        llm.chat(messages)

    opik_callback_handler.flush()

    _assert_llm_span(fake_backend, expected_model, expected_provider, expected_usage)


@pytest.mark.asyncio
@pytest.mark.parametrize("streaming", [False, True])
async def test_llama_index__ollama_llm_achat__model_provider_and_usage_logged(
    fake_backend, streaming
):
    from llama_index.core.llms import ChatMessage

    opik_callback_handler = LlamaIndexCallbackHandler()
    llm = _fake_ollama_llm(CallbackManager([opik_callback_handler]))
    messages = [ChatMessage(role="user", content="hi")]

    if streaming:
        async for _ in await llm.astream_chat(messages):
            pass
    else:
        await llm.achat(messages)

    opik_callback_handler.flush()

    _assert_llm_span(
        fake_backend, llm_constants.OLLAMA_LLAMA, LLMProvider.OLLAMA, _OLLAMA_USAGE
    )


@pytest.mark.parametrize("streaming", [False, True])
def test_llama_index__ollama_llm_complete__usage_logged_on_inner_chat_span_only(
    fake_backend, streaming
):
    opik_callback_handler = LlamaIndexCallbackHandler()
    llm = _fake_ollama_llm(CallbackManager([opik_callback_handler]))

    if streaming:
        list(llm.stream_complete("hi"))
    else:
        llm.complete("hi")

    opik_callback_handler.flush()

    EXPECTED_TRACE_TREES = [
        TraceModel(
            id=ANY_BUT_NONE,
            name="completion",
            input=ANY_BUT_NONE,
            output=ANY_BUT_NONE,
            metadata=ANY_DICT.containing({"created_from": "llama_index"}),
            start_time=ANY_BUT_NONE,
            end_time=ANY_BUT_NONE,
            last_updated_at=ANY_BUT_NONE,
            project_name=OPIK_PROJECT_DEFAULT_NAME,
            spans=[
                SpanModel(
                    id=ANY_BUT_NONE,
                    type="llm",
                    name="llm",
                    input=ANY_BUT_NONE,
                    output=ANY_BUT_NONE,
                    metadata=ANY_DICT.containing({"created_from": "llama_index"}),
                    usage=None,
                    model=None,
                    provider=None,
                    start_time=ANY_BUT_NONE,
                    end_time=ANY_BUT_NONE,
                    project_name=OPIK_PROJECT_DEFAULT_NAME,
                    source="sdk",
                    spans=[
                        SpanModel(
                            id=ANY_BUT_NONE,
                            type="llm",
                            name="llm",
                            input=ANY_BUT_NONE,
                            output=ANY_BUT_NONE,
                            metadata=ANY_DICT.containing(
                                {"created_from": "llama_index"}
                            ),
                            usage=_OLLAMA_USAGE,
                            model=llm_constants.OLLAMA_LLAMA,
                            provider=LLMProvider.OLLAMA,
                            start_time=ANY_BUT_NONE,
                            end_time=ANY_BUT_NONE,
                            project_name=OPIK_PROJECT_DEFAULT_NAME,
                            source="sdk",
                            spans=[],
                        )
                    ],
                )
            ],
            source="sdk",
        )
    ]

    assert_equal(EXPECTED_TRACE_TREES, fake_backend.trace_trees)
