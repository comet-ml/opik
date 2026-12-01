"""Multi-turn test suites: the task runs a whole conversation with the agent
under test, and the suite assertions judge it."""

import json
import logging
from typing import TYPE_CHECKING, Any, Callable, Dict, List, Optional, Tuple, Union

from opik import context_storage, id_helpers, opik_context
from opik.api_objects import opik_client, span, trace
from opik.api_objects.dataset.test_suite import test_suite as test_suite_module
from opik.api_objects.prompt import base_prompt
from opik.decorator import error_info_collector
from opik.evaluation import evaluator
from opik.evaluation.suite_evaluators.llm_judge import (
    strategy_selector as suite_evaluators_strategy,
)
from opik.message_processing.emulation import models
from opik.message_processing.processors import message_processors_chain

if TYPE_CHECKING:
    from opik.api_objects.dataset.test_suite import types as suite_types

LOGGER = logging.getLogger(__name__)

Message = Dict[str, Any]

ConversationTask = Callable[[Dict[str, Any], str], object]
"""`task(data, thread_id)` runs one conversation with the agent under test."""

CONVERSATION_TRACE_NAME = "multi_turn_conversation"
CONVERSATION_SPAN_NAME = "conversation"


def run_multi_turn_tests(
    test_suite: Union[test_suite_module.TestSuite, test_suite_module.TestSuiteVersion],
    task: ConversationTask,
    *,
    experiment_name: Optional[str] = None,
    experiment_name_prefix: Optional[str] = None,
    experiment_config: Optional[Dict[str, Any]] = None,
    prompts: Optional[List[base_prompt.BasePrompt]] = None,
    experiment_tags: Optional[List[str]] = None,
    verbose: int = 2,
    worker_threads: int = 16,
    model: Optional[str] = None,
    generate_report: bool = True,
    report_output_path: Optional[str] = None,
    blueprint_id: Optional[str] = None,
    scoring_tool_strategy: Optional[
        suite_evaluators_strategy.ScoringToolStrategyMode
    ] = None,
) -> "suite_types.TestSuiteResult":
    """
    Run a test suite where each test case is a conversation of several turns.

    ``task(data, thread_id)`` gets the test case data and one ``thread_id``
    for the conversation. It runs the whole conversation: it gets each user
    message, for example from a ``SimulatedUser``, and sends it to the agent
    under test with the ``thread_id``.

    Each conversation is logged as one trace, with a ``conversation`` span
    whose id is the ``thread_id``. Everything the task logs goes under that
    span. Each top-level call under it, for example a call to an agent
    decorated with ``@opik.track``, is one turn: its input is the user
    message and its output is the agent's reply. The suite assertions then
    judge the conversation and the spans.

    Args:
        test_suite: The test suite or test suite version to run.
        task: Runs one conversation with the agent under test.
        experiment_name: Optional explicit name for the experiment.
        experiment_name_prefix: Optional prefix for auto-generated name.
        experiment_config: Optional configuration dict for the experiment.
        prompts: Optional list of Prompt objects to associate.
        experiment_tags: Optional list of tags for the experiment.
        verbose: Verbosity level. 0=silent, 1=summary, 2=detailed (default).
        worker_threads: The number of conversations that run at the same time.
        model: Optional model name for checking assertions.
        generate_report: Whether to generate a JSON report file.
        report_output_path: Optional file path for the report.
        blueprint_id: Optional blueprint to associate with the experiment.
        scoring_tool_strategy: Optional override applied to every LLMJudge
            evaluator in the suite: ``"auto"``, ``"always"`` or ``"never"``.

    Returns:
        TestSuiteResult with pass/fail status based on execution policy.

    Example:
        >>> from opik.simulation import SimulatedUser
        >>> def conversation(data, thread_id):
        ...     user = SimulatedUser(persona=data["persona"], track=False)
        ...     messages = []
        ...     for _ in range(5):
        ...         message = user.generate_response(messages)
        ...         reply = my_agent(message, thread_id=thread_id)
        ...         messages += [
        ...             {"role": "user", "content": message},
        ...             {"role": "assistant", "content": reply},
        ...         ]
        >>> result = opik.run_multi_turn_tests(suite, task=conversation)
    """

    def multi_turn_conversation(data: Dict[str, Any]) -> Dict[str, Any]:
        trace_data = _current_trace()
        thread_id = id_helpers.generate_id()
        _run_in_conversation_span(task, data, trace_data, thread_id)

        before_reply, reply = _split_last_reply(
            _conversation_messages(trace_data.id, thread_id)
        )
        conversation_input = {"messages": before_reply}
        opik_context.update_current_trace(
            name=CONVERSATION_TRACE_NAME,
            thread_id=thread_id,
            input=conversation_input,
        )
        return {"input": conversation_input, "output": {"messages": reply}}

    # The conversation span is the parent of everything the task logs, so the
    # engine must not add a span of its own around the task.
    multi_turn_conversation.opik_tracked = True  # type: ignore[attr-defined]

    return evaluator.run_tests(
        test_suite=test_suite,
        task=multi_turn_conversation,
        experiment_name=experiment_name,
        experiment_name_prefix=experiment_name_prefix,
        experiment_config=experiment_config,
        prompts=prompts,
        experiment_tags=experiment_tags,
        verbose=verbose,
        worker_threads=worker_threads,
        model=model,
        generate_report=generate_report,
        report_output_path=report_output_path,
        blueprint_id=blueprint_id,
        scoring_tool_strategy=scoring_tool_strategy,
    )


def _current_trace() -> trace.TraceData:
    trace_data = context_storage.get_current_context_instance().get_trace_data()
    if trace_data is None:
        raise RuntimeError("The test suite engine did not open a trace for the task.")
    return trace_data


def _run_in_conversation_span(
    task: ConversationTask,
    data: Dict[str, Any],
    trace_data: trace.TraceData,
    thread_id: str,
) -> None:
    storage = context_storage.get_current_context_instance()
    conversation_span = span.SpanData(
        id=thread_id,
        trace_id=trace_data.id,
        name=CONVERSATION_SPAN_NAME,
        input={"data": data, "thread_id": thread_id},
        project_name=trace_data.project_name,
        source=trace_data.source,
        environment=trace_data.environment,
    )
    storage.add_span_data(conversation_span)
    try:
        result = task(data, thread_id)
    except Exception as exception:
        conversation_span.update(error_info=error_info_collector.collect(exception))
        raise
    finally:
        storage.pop_span_data(ensure_id=thread_id)
        conversation_span.init_end_time()
        opik_client.get_global_client().__internal_api__span__(
            **conversation_span.as_parameters
        )

    if result is not None:
        LOGGER.warning(
            "The run_multi_turn_tests task returned a value, which is not used. "
            "The conversation is read from the calls the task logs."
        )


def _conversation_messages(trace_id: str, thread_id: str) -> List[Message]:
    """One user and one assistant message for each top-level call in the conversation."""
    client = opik_client.get_global_client()
    emulator = message_processors_chain.get_local_emulator_message_processor(
        client.__internal_api__message_processor__
    )
    if emulator is None or not emulator.is_active():
        return []

    client.__internal_api__drain_to_processors__()
    _ = emulator.trace_trees
    parents = emulator.parent_span_ids_for_trace(trace_id)
    turns = [
        turn
        for turn in emulator.spans_for_trace(trace_id)
        if parents.get(turn.id) == thread_id
    ]
    if not turns:
        LOGGER.warning(
            "The conversation has no turns. Decorate the agent that the "
            "run_multi_turn_tests task calls with @opik.track."
        )
    return [message for turn in turns for message in _turn_messages(turn)]


def _turn_messages(turn: models.SpanModel) -> List[Message]:
    return [
        {"role": "user", "content": _text(turn.input)},
        {"role": "assistant", "content": _text(turn.output)},
    ]


def _text(value: Any) -> str:
    if isinstance(value, dict):
        value = {key: item for key, item in value.items() if key != "thread_id"}
        if len(value) == 1:
            value = next(iter(value.values()))
    if isinstance(value, str):
        return value
    return json.dumps(value, default=str)


def _split_last_reply(
    messages: List[Message],
) -> Tuple[List[Message], List[Message]]:
    if messages and messages[-1]["role"] == "assistant":
        return messages[:-1], messages[-1:]
    return messages, []
