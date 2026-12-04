import logging
from typing import Any, List, Optional

from crewai import Agent, BaseLLM, Crew, Process, Task

import opik
from opik.integrations.crewai import track_crewai

from . import constants


class _StubLLM(BaseLLM):
    def call(
        self,
        messages: Any,
        tools: Optional[List[Any]] = None,
        callbacks: Optional[List[Any]] = None,
        available_functions: Optional[Any] = None,
        from_task: Optional[Any] = None,
        from_agent: Optional[Any] = None,
        response_model: Optional[Any] = None,
    ) -> str:
        return "Thought: I now can give a great answer\nFinal Answer: stub answer"

    def supports_function_calling(self) -> bool:
        return False

    def supports_stop_words(self) -> bool:
        return False

    def get_context_window_size(self) -> int:
        return 8192


def _build_crew() -> Crew:
    researcher = Agent(
        role="Test Researcher",
        goal="Find basic information",
        backstory="You are a test agent for unit testing.",
        llm=_StubLLM(model="stub-model"),
    )
    task = Task(
        name="simple_research_task",
        description="Briefly explain what {topic} is.",
        expected_output="A very short explanation of {topic}.",
        agent=researcher,
    )
    return Crew(agents=[researcher], tasks=[task], process=Process.sequential)


def test_crewai__kickoff_for_each__input_is_logged_and_no_error_is_logged(
    fake_backend, caplog
):
    crew = _build_crew()
    track_crewai(project_name=constants.PROJECT_NAME, crew=crew)

    inputs = [{"topic": "AI"}, {"topic": "ML"}]
    with caplog.at_level(logging.ERROR):
        results = crew.kickoff_for_each(inputs=inputs)
    opik.flush_tracker()

    assert len(results) == 2

    decorator_errors = [
        record
        for record in caplog.records
        if record.name == "opik.decorator.base_track_decorator"
        and record.levelno >= logging.ERROR
    ]
    assert decorator_errors == []

    assert len(fake_backend.trace_trees) == 1
    trace = fake_backend.trace_trees[0]
    assert trace.name == "kickoff_for_each"
    assert trace.input == {"inputs": inputs}
    assert len(trace.output["output"]) == 2
    assert all("token_usage" not in item for item in trace.output["output"])
    assert [item["raw"] for item in trace.output["output"]] == [
        "stub answer",
        "stub answer",
    ]

    root_span = trace.spans[0]
    assert root_span.name == "kickoff_for_each"
    assert root_span.input == {"inputs": inputs}
    assert root_span.metadata == {"created_from": "crewai"}
    assert [child.name for child in root_span.spans] == ["kickoff", "kickoff"]
    assert [child.input for child in root_span.spans] == inputs
