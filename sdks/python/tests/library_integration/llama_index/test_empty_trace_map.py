import pytest
from llama_index.core import MockEmbedding, Settings, VectorStoreIndex
from llama_index.core.callbacks import CallbackManager
from llama_index.core.vector_stores.types import BasePydanticVectorStore

import opik
from opik import context_storage, opik_context
from opik.integrations.llama_index import LlamaIndexCallbackHandler
from opik.integrations.llama_index import callback as llama_index_callback


class _ExistingStore(BasePydanticVectorStore):
    """Stand-in for an already populated vector store."""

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


@pytest.fixture
def handler(monkeypatch):
    handler = LlamaIndexCallbackHandler()
    monkeypatch.setattr(Settings, "_callback_manager", CallbackManager([handler]))
    monkeypatch.setattr(Settings, "_transformations", None)
    yield handler
    context_storage.get_current_context_instance().clear_all()
    llama_index_callback._llama_root.set(None)


def _load_index_from_existing_store():
    return VectorStoreIndex.from_vector_store(
        _ExistingStore(), embed_model=MockEmbedding(embed_dim=4)
    )


def _assert_handler_state_released(handler):
    assert llama_index_callback._llama_root.get() is None
    assert handler._map_event_id_to_output == {}
    assert handler._map_root_id_to_event_ids == {}
    assert handler._pending_root_output_updates == {}


def test_from_vector_store__ends_index_construction_trace__later_tracked_calls_get_own_traces(
    fake_backend, handler
):
    _load_index_from_existing_store()

    _assert_handler_state_released(handler)
    assert opik_context.get_current_trace_data() is None
    assert opik_context.get_current_span_data() is None

    @opik.track
    def answer(question):
        trace = opik_context.get_current_trace_data()
        return trace.name, trace.id

    first_name, first_id = answer("q1")
    second_name, second_id = answer("q2")
    opik.flush_tracker()
    handler.flush()

    assert first_name == "answer"
    assert second_name == "answer"
    assert first_id != second_id

    assert [trace.name for trace in fake_backend.trace_trees] == [
        "index_construction",
        "answer",
        "answer",
    ]
    index_trace = fake_backend.trace_trees[0]
    assert index_trace.end_time is not None
    assert index_trace.spans == []


def test_from_vector_store_inside_tracked_function__ends_index_construction_span__parent_is_restored(
    fake_backend, handler
):
    @opik.track
    def answer(question):
        return opik_context.get_current_span_data().name

    @opik.track
    def outer():
        _load_index_from_existing_store()
        assert llama_index_callback._llama_root.get() is None
        span_after_load = opik_context.get_current_span_data()
        return span_after_load.name, answer("q1")

    span_name_after_load, answer_span_name = outer()
    opik.flush_tracker()
    handler.flush()

    assert span_name_after_load == "outer"
    assert answer_span_name == "answer"

    assert len(fake_backend.trace_trees) == 1
    outer_trace = fake_backend.trace_trees[0]
    assert outer_trace.name == "outer"
    assert outer_trace.end_time is not None
    assert [span.name for span in outer_trace.spans] == ["outer"]
    outer_span = outer_trace.spans[0]
    assert [span.name for span in outer_span.spans] == [
        "index_construction",
        "answer",
    ]
    index_span = outer_span.spans[0]
    assert index_span.end_time is not None
    assert index_span.spans == []
    _assert_handler_state_released(handler)


@pytest.mark.parametrize("trace_map", [{}, None])
def test_end_trace_with_empty_trace_map__no_active_root__is_noop(
    fake_backend, handler, trace_map
):
    handler.end_trace(trace_id="index_construction", trace_map=trace_map)
    handler.flush()

    assert fake_backend.trace_trees == []
    _assert_handler_state_released(handler)


def test_from_vector_store__skip_index_construction_trace__creates_no_trace(
    fake_backend, monkeypatch
):
    handler = LlamaIndexCallbackHandler(skip_index_construction_trace=True)
    monkeypatch.setattr(Settings, "_callback_manager", CallbackManager([handler]))
    monkeypatch.setattr(Settings, "_transformations", None)

    _load_index_from_existing_store()

    @opik.track
    def answer(question):
        return opik_context.get_current_trace_data().name

    assert answer("q1") == "answer"
    opik.flush_tracker()
    handler.flush()

    assert [trace.name for trace in fake_backend.trace_trees] == ["answer"]
    _assert_handler_state_released(handler)
    context_storage.get_current_context_instance().clear_all()


def test_trace_without_events__root_trace_is_ended_and_sent(fake_backend, handler):
    with Settings.callback_manager.as_trace("query"):
        pass
    handler.flush()

    assert [trace.name for trace in fake_backend.trace_trees] == ["query"]
    assert fake_backend.trace_trees[0].end_time is not None
    assert opik_context.get_current_trace_data() is None
    _assert_handler_state_released(handler)
