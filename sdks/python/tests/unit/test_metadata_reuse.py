import opik
from opik import opik_context
from opik.decorator import tracker

from ..testlib import ANY_BUT_NONE, SpanModel, TraceModel, assert_equal


def test_client_trace__reused_metadata_dict_mutated_in_loop__each_trace_keeps_call_time_values(
    fake_backend,
):
    client = opik.Opik(project_name="metadata-reuse")
    params = {"retrieval": {"top_k": 0}}

    for top_k in (1, 5, 10):
        params["retrieval"]["top_k"] = top_k
        client.trace(name=f"top_k={top_k}", input=params, metadata=params)

    client.flush()

    traces_by_name = {trace.name: trace for trace in fake_backend.trace_trees}
    assert traces_by_name["top_k=1"].metadata == {"retrieval": {"top_k": 1}}
    assert traces_by_name["top_k=5"].metadata == {"retrieval": {"top_k": 5}}
    assert traces_by_name["top_k=10"].metadata == {"retrieval": {"top_k": 10}}
    assert traces_by_name["top_k=1"].input == {"retrieval": {"top_k": 1}}
    assert traces_by_name["top_k=5"].input == {"retrieval": {"top_k": 5}}
    assert traces_by_name["top_k=10"].input == {"retrieval": {"top_k": 10}}


def test_client_span__reused_metadata_dict_mutated_in_loop__each_span_keeps_call_time_values(
    fake_backend,
):
    client = opik.Opik(project_name="metadata-reuse")
    params = {"retrieval": {"top_k": 0}}

    for top_k in (1, 5, 10):
        params["retrieval"]["top_k"] = top_k
        client.span(name=f"top_k={top_k}", input=params, metadata=params)

    client.flush()

    spans_by_name = {span.name: span for span in fake_backend.span_trees}
    assert spans_by_name["top_k=1"].metadata == {"retrieval": {"top_k": 1}}
    assert spans_by_name["top_k=5"].metadata == {"retrieval": {"top_k": 5}}
    assert spans_by_name["top_k=10"].metadata == {"retrieval": {"top_k": 10}}
    assert spans_by_name["top_k=1"].input == {"retrieval": {"top_k": 1}}
    assert spans_by_name["top_k=5"].input == {"retrieval": {"top_k": 5}}
    assert spans_by_name["top_k=10"].input == {"retrieval": {"top_k": 10}}


def test_trace_update__caller_mutates_nested_metadata_before_flush__logged_metadata_unchanged(
    fake_backend,
):
    client = opik.Opik(project_name="metadata-reuse")
    trace = client.trace(name="trace-update")
    metadata = {"retrieval": {"top_k": 1}}

    trace.update(metadata=metadata)
    metadata["retrieval"]["top_k"] = 99
    client.flush()

    assert len(fake_backend.trace_trees) == 1
    assert fake_backend.trace_trees[0].metadata == {"retrieval": {"top_k": 1}}


def test_span_update__caller_mutates_nested_metadata_before_flush__logged_metadata_unchanged(
    fake_backend,
):
    client = opik.Opik(project_name="metadata-reuse")
    span = client.span(name="span-update")
    metadata = {"retrieval": {"top_k": 1}}

    span.update(metadata=metadata)
    metadata["retrieval"]["top_k"] = 99
    client.flush()

    assert len(fake_backend.span_trees) == 1
    assert fake_backend.span_trees[0].metadata == {"retrieval": {"top_k": 1}}


def test_track__update_current_span_then_nested_metadata_mutated__logged_span_keeps_call_time_values(
    fake_backend,
):
    metadata = {"retrieval": {"top_k": 1}}

    @tracker.track
    def f():
        opik_context.update_current_span(metadata=metadata)
        metadata["retrieval"]["top_k"] = 99
        return "ok"

    f()
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={},
        output={"output": "ok"},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={},
                output={"output": "ok"},
                metadata={"retrieval": {"top_k": 1}},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__update_current_trace_then_nested_metadata_mutated__logged_trace_keeps_call_time_values(
    fake_backend,
):
    metadata = {"retrieval": {"top_k": 1}}

    @tracker.track
    def f():
        opik_context.update_current_trace(metadata=metadata)
        metadata["retrieval"]["top_k"] = 99
        return "ok"

    f()
    tracker.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_BUT_NONE,
        name="f",
        input={},
        output={"output": "ok"},
        metadata={"retrieval": {"top_k": 1}},
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_BUT_NONE,
                name="f",
                input={},
                output={"output": "ok"},
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                source="sdk",
            )
        ],
        source="sdk",
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])


def test_track__decorator_metadata_mutated_after_call__logged_metadata_keeps_call_time_values(
    fake_backend,
):
    metadata = {"retrieval": {"top_k": 1}}

    @tracker.track(metadata=metadata)
    def f():
        return "ok"

    f()
    metadata["retrieval"]["top_k"] = 99
    tracker.flush_tracker()

    assert len(fake_backend.trace_trees) == 1
    trace_tree = fake_backend.trace_trees[0]
    assert trace_tree.spans[0].metadata == {"retrieval": {"top_k": 1}}
    assert trace_tree.metadata == {"retrieval": {"top_k": 1}}
