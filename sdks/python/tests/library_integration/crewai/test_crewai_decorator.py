from typing import Any, Dict

import pydantic

from opik.integrations.crewai import crewai_decorator

import opik

from ...testlib import ANY_BUT_NONE, ANY_STRING, SpanModel, TraceModel, assert_equal


class _FakeCrewOutput(pydantic.BaseModel):
    raw: str
    token_usage: Dict[str, Any] = {"total_tokens": 1}


def test_crewai_decorator__kickoff_for_each__inputs_and_outputs_logged(fake_backend):
    decorator = crewai_decorator.CrewAITrackDecorator()

    @decorator.track(project_name="crewai-test")
    def kickoff_for_each(crew, inputs):
        return [_FakeCrewOutput(raw=item["topic"]) for item in inputs]

    inputs = [{"topic": "AI"}, {"topic": "ML"}]
    kickoff_for_each(object(), inputs=inputs)
    opik.flush_tracker()

    EXPECTED_TRACE_TREE = TraceModel(
        id=ANY_STRING,
        name="kickoff_for_each",
        input={"inputs": inputs},
        output={"output": [{"raw": "AI"}, {"raw": "ML"}]},
        metadata={"created_from": "crewai"},
        tags=["crewai"],
        project_name="crewai-test",
        start_time=ANY_BUT_NONE,
        end_time=ANY_BUT_NONE,
        last_updated_at=ANY_BUT_NONE,
        spans=[
            SpanModel(
                id=ANY_STRING,
                name="kickoff_for_each",
                input={"inputs": inputs},
                output={"output": [{"raw": "AI"}, {"raw": "ML"}]},
                metadata={"created_from": "crewai"},
                tags=["crewai"],
                type="general",
                project_name="crewai-test",
                start_time=ANY_BUT_NONE,
                end_time=ANY_BUT_NONE,
                spans=[],
            )
        ],
    )

    assert len(fake_backend.trace_trees) == 1
    assert_equal(EXPECTED_TRACE_TREE, fake_backend.trace_trees[0])
