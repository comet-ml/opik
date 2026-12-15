import importlib.util
import logging
import sys
import types
from typing import Any, Dict, List, Optional

import pydantic
import pytest

import opik
from opik.api_objects import span
from opik.decorator import arguments_helpers
from ....testlib import (
    ANY_BUT_NONE,
    ANY_DICT,
    ANY_STRING,
    SpanModel,
    TraceModel,
    assert_equal,
)


@pytest.fixture
def crewai_decorator_mod(monkeypatch: pytest.MonkeyPatch) -> Any:
    if importlib.util.find_spec("crewai") is None:
        stub: Any = types.ModuleType("crewai")
        stub.Crew = type("Crew", (), {})
        stub.Agent = type("Agent", (), {})
        stub.Task = type("Task", (), {})
        stub.Flow = type("Flow", (), {})
        monkeypatch.setitem(sys.modules, "crewai", stub)

    from opik.integrations.crewai import crewai_decorator

    return crewai_decorator


class _DummyCrewOutput(pydantic.BaseModel):
    raw: str
    token_usage: Dict[str, int]


class _DummyCrew:
    def kickoff(self, inputs: Optional[Dict[str, Any]] = None) -> _DummyCrewOutput:
        return _DummyCrewOutput(
            raw=f"single:{inputs}",
            token_usage={"total_tokens": 10},
        )

    def kickoff_for_each(
        self, inputs: Optional[List[Dict[str, Any]]] = None
    ) -> List[_DummyCrewOutput]:
        if inputs is None:
            return []
        return [
            _DummyCrewOutput(
                raw=f"item:{item['topic']}",
                token_usage={"total_tokens": 5},
            )
            for item in inputs
        ]


def _build_wrapped_crew_class(
    crewai_decorator_mod: Any, metadata: Optional[Dict[str, Any]] = None
) -> type[_DummyCrew]:
    decorator_factory = crewai_decorator_mod.CrewAITrackDecorator()
    wrapper = decorator_factory.track(
        tags=["crewai"],
        metadata=metadata,
    )

    class WrappedCrew(_DummyCrew):
        kickoff = wrapper(_DummyCrew.kickoff)
        kickoff_for_each = wrapper(_DummyCrew.kickoff_for_each)

    return WrappedCrew


def test_kickoff_for_each_keyword_inputs__logs_inputs_outputs_and_no_errors(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    WrappedCrew = _build_wrapped_crew_class(crewai_decorator_mod)
    crew = WrappedCrew()
    batch_inputs = [{"topic": "AI"}, {"topic": "Observability"}]

    with caplog.at_level(logging.ERROR):
        results = crew.kickoff_for_each(inputs=batch_inputs)
        opik.flush_tracker()

    assert len(results) == 2
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]

    expected_output = {
        "output": [
            {"raw": "item:AI"},
            {"raw": "item:Observability"},
        ]
    }
    expected_trace = TraceModel(
        end_time=ANY_BUT_NONE,
        id=ANY_STRING,
        input={"inputs": batch_inputs},
        name="kickoff_for_each",
        output=expected_output,
        start_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        metadata={"created_from": "crewai"},
        tags=["crewai"],
        error_info=None,
        spans=[
            SpanModel(
                end_time=ANY_BUT_NONE,
                id=ANY_STRING,
                input={"inputs": batch_inputs},
                name="kickoff_for_each",
                output=expected_output,
                start_time=ANY_BUT_NONE,
                type="general",
                metadata={"created_from": "crewai"},
                tags=["crewai"],
                spans=[],
                error_info=None,
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected=expected_trace, actual=fake_backend.trace_trees[0])


def test_kickoff_for_each_positional_inputs__logs_inputs_and_outputs(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    WrappedCrew = _build_wrapped_crew_class(crewai_decorator_mod)
    crew = WrappedCrew()
    batch_inputs = [{"topic": "Agents"}]

    with caplog.at_level(logging.ERROR):
        results = crew.kickoff_for_each(batch_inputs)
        opik.flush_tracker()

    assert len(results) == 1
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]

    expected_output = {"output": [{"raw": "item:Agents"}]}
    expected_trace = TraceModel(
        end_time=ANY_BUT_NONE,
        id=ANY_STRING,
        input={"inputs": batch_inputs},
        name="kickoff_for_each",
        output=expected_output,
        start_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        metadata={"created_from": "crewai"},
        tags=["crewai"],
        error_info=None,
        spans=[
            SpanModel(
                end_time=ANY_BUT_NONE,
                id=ANY_STRING,
                input={"inputs": batch_inputs},
                name="kickoff_for_each",
                output=expected_output,
                start_time=ANY_BUT_NONE,
                type="general",
                metadata={"created_from": "crewai"},
                tags=["crewai"],
                spans=[],
                error_info=None,
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected=expected_trace, actual=fake_backend.trace_trees[0])


def test_kickoff_for_each_empty_and_none_inputs__handles_safely(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    WrappedCrew = _build_wrapped_crew_class(crewai_decorator_mod)
    crew = WrappedCrew()

    with caplog.at_level(logging.WARNING):
        empty_results = crew.kickoff_for_each(inputs=[])
        none_results = crew.kickoff_for_each(inputs=None)
        opik.flush_tracker()

    assert empty_results == []
    assert none_results == []
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]
    assert any("Expected list inputs" in record.message for record in caplog.records)

    assert len(fake_backend.trace_trees) == 2
    assert fake_backend.trace_trees[0].spans[0].input == {"inputs": []}
    assert fake_backend.trace_trees[0].spans[0].output == {"output": []}
    assert fake_backend.trace_trees[1].spans[0].input == {}
    assert fake_backend.trace_trees[1].spans[0].output == {"output": []}


def test_kickoff_for_each_failure__records_error_and_propagates_exception(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    decorator_factory = crewai_decorator_mod.CrewAITrackDecorator()
    wrapper = decorator_factory.track()

    class FailingCrew:
        @wrapper
        def kickoff_for_each(self, inputs: List[Dict[str, Any]]) -> List[Any]:
            raise RuntimeError("crew run failed")

    crew = FailingCrew()
    batch_inputs = [{"topic": "Failure"}]

    with caplog.at_level(logging.ERROR):
        with pytest.raises(RuntimeError, match="crew run failed"):
            crew.kickoff_for_each(inputs=batch_inputs)
        opik.flush_tracker()

    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]

    expected_trace = TraceModel(
        end_time=ANY_BUT_NONE,
        id=ANY_STRING,
        input={"inputs": batch_inputs},
        name="kickoff_for_each",
        output=None,
        start_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        metadata={"created_from": "crewai", "object_type": "crew"},
        tags=["crewai"],
        error_info=ANY_DICT,
        spans=[
            SpanModel(
                end_time=ANY_BUT_NONE,
                id=ANY_STRING,
                input={"inputs": batch_inputs},
                name="kickoff_for_each",
                output=None,
                start_time=ANY_BUT_NONE,
                type="general",
                metadata={"created_from": "crewai", "object_type": "crew"},
                tags=["crewai"],
                spans=[],
                error_info=ANY_DICT,
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(expected=expected_trace, actual=fake_backend.trace_trees[0])


def test_kickoff_single__preserves_existing_input_and_output_shape(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    WrappedCrew = _build_wrapped_crew_class(
        crewai_decorator_mod, metadata={"created_from": "crewai"}
    )
    crew = WrappedCrew()

    with caplog.at_level(logging.ERROR):
        result = crew.kickoff(inputs={"topic": "Single"})
        second_result = crew.kickoff(inputs={"topic": "Second"})
        opik.flush_tracker()

    assert result.raw == "single:{'topic': 'Single'}"
    assert second_result.raw == "single:{'topic': 'Second'}"
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]

    assert len(fake_backend.trace_trees) == 2
    assert fake_backend.trace_trees[0].spans[0].input == {"topic": "Single"}
    assert fake_backend.trace_trees[0].spans[0].output == {
        "raw": "single:{'topic': 'Single'}"
    }
    assert fake_backend.trace_trees[1].spans[0].input == {"topic": "Second"}
    assert fake_backend.trace_trees[1].spans[0].output == {
        "raw": "single:{'topic': 'Second'}"
    }


def test_end_span_inputs_preprocessor__missing_object_type_preserves_output(
    crewai_decorator_mod: Any,
) -> None:
    decorator = crewai_decorator_mod.CrewAITrackDecorator()
    span_data = span.SpanData(
        id="span-1",
        trace_id="trace-1",
        metadata={"created_from": "crewai"},
    )

    params = decorator._end_span_inputs_preprocessor(
        output={"raw": "ok"},
        capture_output=True,
        current_span_data=span_data,
    )

    assert isinstance(params, arguments_helpers.EndSpanParameters)
    assert params.output == {"output": {"raw": "ok"}}
    assert params.metadata == {"created_from": "crewai"}
