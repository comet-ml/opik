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


@pytest.fixture
def crewai_decorator_mod(monkeypatch: pytest.MonkeyPatch) -> Any:
    if importlib.util.find_spec("crewai") is None:
        monkeypatch.setitem(sys.modules, "crewai", types.ModuleType("crewai"))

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

    def kickoff_for_each(self, inputs: List[Dict[str, Any]]) -> List[_DummyCrewOutput]:
        return [
            _DummyCrewOutput(
                raw=f"item:{item['topic']}",
                token_usage={"total_tokens": 5},
            )
            for item in inputs
        ]


def _build_wrapped_crew_class(crewai_decorator_mod: Any) -> type[_DummyCrew]:
    decorator_factory = crewai_decorator_mod.CrewAITrackDecorator()
    wrapper = decorator_factory.track(
        tags=["crewai"],
        metadata={"created_from": "crewai"},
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

    assert len(fake_backend.trace_trees) == 1
    span = fake_backend.trace_trees[0].spans[0]
    assert span.name == "kickoff_for_each"
    assert span.input == {"inputs": batch_inputs}
    assert span.output == {
        "output": [
            {"raw": "item:AI"},
            {"raw": "item:Observability"},
        ]
    }
    assert "object_type" not in (span.metadata or {})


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

    span = fake_backend.trace_trees[0].spans[0]
    assert span.input == {"inputs": batch_inputs}
    assert span.output == {"output": [{"raw": "item:Agents"}]}


def test_kickoff_single__preserves_existing_input_and_output_shape(
    fake_backend: Any, caplog: Any, crewai_decorator_mod: Any
) -> None:
    WrappedCrew = _build_wrapped_crew_class(crewai_decorator_mod)
    crew = WrappedCrew()

    with caplog.at_level(logging.ERROR):
        result = crew.kickoff(inputs={"topic": "Single"})
        opik.flush_tracker()

    assert result.raw == "single:{'topic': 'Single'}"
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]

    span = fake_backend.trace_trees[0].spans[0]
    assert span.input == {"topic": "Single"}
    assert span.output == {"raw": "single:{'topic': 'Single'}"}


def test_end_span_inputs_preprocessor__missing_object_type_does_not_raise(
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
    assert params.output == {}
    assert params.metadata == {"created_from": "crewai"}
