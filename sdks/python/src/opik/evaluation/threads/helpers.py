import logging
from typing import List, Callable, Optional

from . import evaluation_result
from ...api_objects import opik_client
from ...api_objects.conversation import conversation_thread, conversation_factory
from ...rest_api import TraceThread, JsonListStringPublic, TracePublic
from ...types import BatchFeedbackScoreDict
from ...api_objects.threads import threads_client

LOGGER = logging.getLogger(__name__)


def log_feedback_scores(
    results: List[evaluation_result.ThreadEvaluationResult],
    project_name: Optional[str],
    client: threads_client.ThreadsClient,
) -> None:
    for result in results:
        feedback_scores = [
            BatchFeedbackScoreDict(
                id=result.thread_id,
                name=score.name,
                value=score.value,
                reason=score.reason,
            )
            for score in result.scores
            if not score.scoring_failed
        ]
        if not feedback_scores:
            continue

        client.log_threads_feedback_scores(
            scores=feedback_scores,
            project_name=project_name,
        )


def load_conversation_thread(
    thread: TraceThread,
    trace_input_transform: Callable[[JsonListStringPublic], str],
    trace_output_transform: Callable[[JsonListStringPublic], str],
    max_results: int,
    project_name: Optional[str],
    client: opik_client.Opik,
    trace_context_transform: Optional[
        Callable[[TracePublic], Optional[List[str]]]
    ] = None,
) -> conversation_thread.ConversationThread:
    # The public search_traces would add its own max_results warning to the one below.
    traces = client.__internal_api__search_traces__(
        project_name=project_name,
        # A thread id is a free-form string, so a value containing a double
        # quote would otherwise terminate the literal early and make the
        # filter match other threads' traces. The OQL parser reads a doubled
        # quote inside a double-quoted literal as one quote character.
        filter_string=f'thread_id = "{thread.id.replace(chr(34), chr(34) * 2)}"',
        max_results=max_results,
        truncate=False,
    )
    # The backend counts two messages per trace.
    trace_count = (
        thread.number_of_messages // 2
        if thread.number_of_messages is not None
        else None
    )
    if len(traces) == max_results and (
        trace_count is None or trace_count > len(traces)
    ):
        # Traces come back newest first, so the ones past the limit are the
        # start of the conversation.
        LOGGER.warning(
            "Thread '%s' has %s the max_traces_per_thread=%d "
            "limit. Only its %d most recent traces are evaluated, so the start "
            "of the conversation is missing: raise max_traces_per_thread to "
            "evaluate the whole thread.",
            thread.id,
            f"{trace_count} traces, more than"
            if trace_count is not None
            else f"at least {len(traces)} traces, reaching",
            max_results,
            len(traces),
        )
    return conversation_factory.create_conversation_from_traces(
        traces=traces,
        input_transform=trace_input_transform,
        output_transform=trace_output_transform,
        context_transform=trace_context_transform,
    )
