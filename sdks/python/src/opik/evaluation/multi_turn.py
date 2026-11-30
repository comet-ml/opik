"""Multi-turn test suites: a user and the agent under test talk for several turns,
and the suite assertions judge the whole conversation."""

from typing import TYPE_CHECKING, Any, Callable, Dict, List, Optional, Union

import opik
from opik import id_helpers, opik_context
from opik.api_objects.dataset.test_suite import test_suite as test_suite_module
from opik.api_objects.prompt import base_prompt
from opik.evaluation import evaluator
from opik.evaluation.suite_evaluators.llm_judge import (
    strategy_selector as suite_evaluators_strategy,
)
from opik.simulation import SimulatedUser

if TYPE_CHECKING:
    from opik.api_objects.dataset.test_suite import types as suite_types

Message = Dict[str, Any]

ConversationTask = Callable[[Dict[str, Any], List[Message], str], Union[str, Message]]
"""`task(data, messages, thread_id)` returns the agent's reply to `messages[-1]`."""

ConversationUser = Callable[[Dict[str, Any], List[Message]], Union[str, Message, None]]
"""`user(data, messages)` returns the next user message, or None to end the
conversation."""

CONVERSATION_TRACE_NAME = "multi_turn_conversation"


def run_multi_turn_tests(
    test_suite: Union[test_suite_module.TestSuite, test_suite_module.TestSuiteVersion],
    task: ConversationTask,
    *,
    user: Optional[ConversationUser] = None,
    max_turns: int = 5,
    user_model: Optional[str] = None,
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

    Each turn, ``user`` gives the next user message and ``task`` gives the
    agent's reply. The suite assertions then judge the whole conversation,
    which is logged as one trace with a ``turn_<n>`` span for each turn.

    ``task(data, messages, thread_id)`` gets the test case data, the
    conversation so far in the OpenAI message format (ending with the new
    user message), and one ``thread_id`` per conversation. It returns the
    reply as text or as an assistant message.

    ``user(data, messages)`` returns the next user message as text or as a
    message, or ``None`` to end the conversation. By default, an LLM plays
    the test case's ``persona``, and sends its ``first_message`` first.

    The runner reads two more keys of the test case data: ``history``, the
    messages the conversation starts from, and ``max_turns``, which overrides
    the argument. All other keys are free-form and passed to ``task`` and
    ``user``.

    Args:
        test_suite: The test suite or test suite version to run.
        task: Calls the agent under test for one turn.
        user: Gives the next user message. Defaults to a simulated user.
        max_turns: The most user messages in one conversation.
        user_model: The model of the default simulated user.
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
        >>> def conversation_turn(data, messages, thread_id):
        ...     return my_agent(messages[-1]["content"], thread_id=thread_id)
        >>> result = opik.run_multi_turn_tests(suite, task=conversation_turn)
    """

    def conversation(data: Dict[str, Any]) -> Dict[str, Any]:
        messages = run_conversation(
            task=task,
            user=user or _simulated_user(data, user_model),
            data=data,
            max_turns=int(data.get("max_turns") or max_turns),
        )
        opik_context.update_current_trace(name=CONVERSATION_TRACE_NAME)
        return {"input": data, "output": {"messages": messages}}

    return evaluator.run_tests(
        test_suite=test_suite,
        task=conversation,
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


def run_conversation(
    task: ConversationTask,
    user: ConversationUser,
    data: Dict[str, Any],
    max_turns: int,
) -> List[Message]:
    thread_id = id_helpers.generate_id()
    messages: List[Message] = list(data.get("history") or [])

    for turn in range(1, max_turns + 1):
        user_message = user(data, list(messages))
        if user_message is None:
            break
        messages.append(_message("user", user_message))

        with opik.start_as_current_span(
            name=f"turn_{turn}",
            input={"messages": messages[-1:]},
            metadata={"thread_id": thread_id},
        ) as turn_span:
            messages.append(
                _message("assistant", task(data, list(messages), thread_id))
            )
            turn_span.update(output={"messages": messages[-1:]})

    return messages


def _simulated_user(data: Dict[str, Any], model: Optional[str]) -> ConversationUser:
    persona = data.get("persona")
    if not persona:
        raise ValueError(
            "The test case data needs a 'persona' for the simulated user, "
            "unless run_multi_turn_tests gets a `user`."
        )
    simulator = SimulatedUser(
        persona=persona, model=model, track=False, fallback_on_error=False
    )
    history_length = len(data.get("history") or [])

    def next_message(data: Dict[str, Any], messages: List[Message]) -> str:
        if len(messages) == history_length and data.get("first_message"):
            return data["first_message"]
        return simulator.generate_response(messages)

    return next_message


def _message(role: str, value: Union[str, Message]) -> Message:
    if isinstance(value, str):
        return {"role": role, "content": value}
    if isinstance(value, dict) and "content" in value:
        return {**value, "role": role}
    raise TypeError(
        f"A {role} message must be text or a dict with 'content', "
        f"got {type(value).__name__}."
    )
