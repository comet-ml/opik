import asyncio
import logging
from typing import Optional, Union, Any, List, Dict

import pydantic

from opik.evaluation.metrics.conversation import helpers as conversation_helpers
from opik.evaluation.metrics.conversation import types as conversation_types
import opik.exceptions as exceptions
from opik.evaluation.metrics import score_result
from opik.evaluation.metrics.conversation.conversation_thread_metric import (
    ConversationThreadMetric,
)
from opik.evaluation.metrics.llm_judges import parsing_helpers
from opik.evaluation.models import base_model, models_factory
from . import schema, templates

LOGGER = logging.getLogger(__name__)


class ConversationalCoherenceMetric(ConversationThreadMetric):
    """
    Calculates the conversational coherence metric for a given conversation thread.
    This metric assesses the coherence and relevance across a series of conversation
    turns by evaluating the consistency in responses, logical flow, and overall
    context maintenance. It evaluates whether the conversation session felt like a
    natural, adaptive, helpful interaction.

    The ``ConversationalCoherenceMetric`` builds a sliding window of dialogue turns for
    each turn in the conversation. It then uses a language model to evaluate whether
    the final `assistant` message within each window is relevant and coherent in
    relation to the preceding conversational context.

    Only windows that end with an `assistant` reply are graded: a window whose last
    message is from the `user`, or is an assistant message carrying no text, has no
    answer to assess, so it neither costs a model call nor counts towards the score.
    A conversation with no assistant reply at all therefore has nothing to grade,
    and raises rather than scoring it as incoherent.

    It supports both synchronous and asynchronous operations to
    accommodate the model's operation type. It returns a score between `0.0` and `1.0`,
    where `0.0` indicates a low coherence score and `1.0` indicates a high coherence score.

    The metric is **context aware**: when an agent message carries the documents it was
    generated from - the ``context`` key, populated by the ``trace_context_transform``
    argument of :func:`opik.evaluation.evaluate_threads` - those documents are rendered
    next to that message, so the judge sees each answer alongside what the agent had
    available when it wrote it. What the metric measures does not change: every window
    is still judged on whether its final `assistant` message is relevant to the turns
    preceding it, and a window in which no message carries documents is evaluated with
    the original prompt, unchanged.

    Args:
        model: The model to use for
            evaluating the conversation. If a string is provided, it will be used to
            fetch the model from the LiteLLM API. If a base_model.OpikBaseModel is
            provided, it will be used directly. Default is None.
        name: The name of the metric. The default is "conversational_coherence_score".
        include_reason: Whether to include the reason for the score in the
            result. Default is True.
        track: Whether to track the metric. Default is True.
        project_name: The name of the project to track the metric in.
            Default is None.
        window_size: The window size to use for calculating the score. It defines the
            maximal number of historical turns to include in each window when assessing
            the coherence of the current turn in the conversation. Default is 10.
            Must be at least 1.
        temperature: The temperature to use for the model. Defaults to 1e-8.
        reasoning_effort: Optional reasoning effort level for the model. Applies to
            providers/models that expose a reasoning_effort parameter (e.g. OpenAI
            gpt-5 family). Supported values typically include "minimal", "low",
            "medium", "high". Defaults to None (provider default applies — typically "medium" for OpenAI reasoning models). Pass explicitly if you want to cut token spend on reasoning.

    Raises:
        ValueError: If ``window_size`` is less than 1.

    Example:
        >>> from opik.evaluation.metrics import ConversationalCoherenceMetric
        >>> conversation = [
        >>>     {"role": "user", "content": "Hello!"},
        >>>     {"role": "assistant", "content": "Hi there!"},
        >>>     {"role": "user", "content": "How are you?"},
        >>>     {"role": "assistant", "content": "I'm doing well, thank you!"},
        >>> ]
        >>> metric = ConversationalCoherenceMetric()
        >>> result = metric.score(conversation)
        >>> if result.scoring_failed:
        >>>     print(f"Scoring failed: {result.reason}")
        >>> else:
        >>>     print(result.value)
    """

    def __init__(
        self,
        model: Optional[Union[str, base_model.OpikBaseModel]] = None,
        name: str = "conversational_coherence_score",
        include_reason: bool = True,
        track: bool = True,
        project_name: Optional[str] = None,
        window_size: int = 10,
        temperature: float = 1e-8,
        reasoning_effort: Optional[str] = None,
    ):
        if window_size < 1:
            raise ValueError(f"window_size must be at least 1, got {window_size}.")

        super().__init__(
            name=name,
            track=track,
            project_name=project_name,
        )
        self._include_reason = include_reason
        self._window_size = window_size

        self._init_model(
            model, temperature=temperature, reasoning_effort=reasoning_effort
        )

    def _init_model(
        self,
        model: Optional[Union[str, base_model.OpikBaseModel]],
        temperature: float,
        reasoning_effort: Optional[str],
    ) -> None:
        if isinstance(model, base_model.OpikBaseModel):
            self._model = model
        else:
            model_kwargs: Dict[str, Any] = {"temperature": temperature}
            if reasoning_effort is not None:
                model_kwargs["reasoning_effort"] = reasoning_effort
            self._model = models_factory.get(
                model_name=model, track=self.track, **model_kwargs
            )

    def score(
        self,
        conversation: conversation_types.Conversation,
        **ignored_kwargs: Any,
    ) -> score_result.ScoreResult:
        return self._calculate_score(conversation=conversation)

    async def ascore(
        self,
        conversation: conversation_types.Conversation,
        **ignored_kwargs: Any,
    ) -> score_result.ScoreResult:
        return await self._a_calculate_score(conversation=conversation)

    def _calculate_score(
        self,
        conversation: conversation_types.Conversation,
    ) -> score_result.ScoreResult:
        try:
            windows_to_grade = _windows_to_grade(
                conversation_helpers.extract_turns_windows_from_conversation(
                    conversation=conversation, window_size=self._window_size
                )
            )

            verdicts = [
                self._evaluate_window(conversation_sliding_window=window)
                for window in windows_to_grade
            ]

            score = _score_from_verdicts(verdicts=verdicts)
            reason = (
                self._reason_from_verdicts(score=score, verdicts=verdicts)
                if self._include_reason
                else None
            )
            return score_result.ScoreResult(name=self.name, value=score, reason=reason)
        except Exception as e:
            LOGGER.error(f"Failed to calculate conversational coherence score: {e}")
            raise exceptions.MetricComputationError(
                f"Failed to calculate conversational coherence score: {e}"
            ) from e

    async def _a_calculate_score(
        self,
        conversation: conversation_types.Conversation,
    ) -> score_result.ScoreResult:
        try:
            windows_to_grade = _windows_to_grade(
                conversation_helpers.extract_turns_windows_from_conversation(
                    conversation=conversation, window_size=self._window_size
                )
            )

            verdicts = list(
                await asyncio.gather(
                    *[
                        self._a_evaluate_window(conversation_sliding_window=window)
                        for window in windows_to_grade
                    ]
                )
            )

            score = _score_from_verdicts(verdicts=verdicts)
            reason = (
                await self._a_reason_from_verdicts(score=score, verdicts=verdicts)
                if self._include_reason
                else None
            )
            return score_result.ScoreResult(name=self.name, value=score, reason=reason)
        except Exception as e:
            LOGGER.error(f"Failed to calculate conversational coherence score: {e}")
            raise exceptions.MetricComputationError(
                f"Failed to calculate conversational coherence score: {e}"
            )

    def _evaluate_window(
        self, conversation_sliding_window: conversation_types.Conversation
    ) -> schema.EvaluateConversationCoherenceResponse:
        if not _has_retrieved_documents(conversation_sliding_window):
            return self._evaluate_conversation(
                conversation_sliding_window=conversation_sliding_window
            )
        return self._evaluate_conversation_with_documents(
            conversation_sliding_window=conversation_sliding_window
        )

    async def _a_evaluate_window(
        self, conversation_sliding_window: conversation_types.Conversation
    ) -> schema.EvaluateConversationCoherenceResponse:
        if not _has_retrieved_documents(conversation_sliding_window):
            return await self._a_evaluate_conversation(
                conversation_sliding_window=conversation_sliding_window
            )
        return await self._a_evaluate_conversation_with_documents(
            conversation_sliding_window=conversation_sliding_window
        )

    def _reason_from_verdicts(
        self, score: float, verdicts: List[schema.EvaluateConversationCoherenceResponse]
    ) -> str:
        irrelevancies: List[Dict[str, str]] = _extract_irrelevancies_from_verdicts(
            verdicts
        )
        messages = templates.build_reason_messages(
            score=score, irrelevancies=irrelevancies
        )
        message = self._model.generate_chat_completion(
            messages=messages, response_format=schema.ScoreReasonResponse
        )
        return _generate_reason_from_model_output(model_output=message["content"])

    async def _a_reason_from_verdicts(
        self, score: float, verdicts: List[schema.EvaluateConversationCoherenceResponse]
    ) -> str:
        irrelevancies: List[Dict[str, str]] = _extract_irrelevancies_from_verdicts(
            verdicts
        )
        messages = templates.build_reason_messages(
            score=score, irrelevancies=irrelevancies
        )
        message = await self._model.agenerate_chat_completion(
            messages=messages, response_format=schema.ScoreReasonResponse
        )
        return _generate_reason_from_model_output(model_output=message["content"])

    def _evaluate_conversation(
        self, conversation_sliding_window: conversation_types.Conversation
    ) -> schema.EvaluateConversationCoherenceResponse:
        messages = templates.build_evaluate_conversation_messages(
            sliding_window=conversation_sliding_window
        )

        message = self._model.generate_chat_completion(
            messages=messages,
            response_format=schema.EvaluateConversationCoherenceResponse,
        )
        return _evaluate_conversation_from_model_output(model_output=message["content"])

    async def _a_evaluate_conversation(
        self, conversation_sliding_window: conversation_types.Conversation
    ) -> schema.EvaluateConversationCoherenceResponse:
        messages = templates.build_evaluate_conversation_messages(
            sliding_window=conversation_sliding_window
        )

        message = await self._model.agenerate_chat_completion(
            messages=messages,
            response_format=schema.EvaluateConversationCoherenceResponse,
        )
        return _evaluate_conversation_from_model_output(model_output=message["content"])

    def _evaluate_conversation_with_documents(
        self,
        conversation_sliding_window: conversation_types.Conversation,
    ) -> schema.EvaluateConversationCoherenceResponse:
        messages = templates.build_evaluate_conversation_with_documents_messages(
            sliding_window=conversation_sliding_window
        )
        message = self._model.generate_chat_completion(
            messages=messages,
            response_format=schema.EvaluateConversationCoherenceResponse,
        )
        return _evaluate_conversation_from_model_output(model_output=message["content"])

    async def _a_evaluate_conversation_with_documents(
        self,
        conversation_sliding_window: conversation_types.Conversation,
    ) -> schema.EvaluateConversationCoherenceResponse:
        messages = templates.build_evaluate_conversation_with_documents_messages(
            sliding_window=conversation_sliding_window
        )
        message = await self._model.agenerate_chat_completion(
            messages=messages,
            response_format=schema.EvaluateConversationCoherenceResponse,
        )
        return _evaluate_conversation_from_model_output(model_output=message["content"])


def _generate_reason_from_model_output(model_output: str) -> str:
    try:
        dict_content = parsing_helpers.extract_json_content_or_raise(model_output)
        return schema.ScoreReasonResponse.model_validate(dict_content).reason
    except pydantic.ValidationError as e:
        LOGGER.warning(
            f"Failed to parse coherence score reason from the LLM output: {model_output}, reason: {e}",
            exc_info=True,
        )
        raise e


def _extract_irrelevancies_from_verdicts(
    verdicts: List[schema.EvaluateConversationCoherenceResponse],
) -> List[Dict[str, str]]:
    return [
        {"message_number": f"{index + 1}", "reason": verdict.reason}
        for index, verdict in enumerate(verdicts)
        if parsing_helpers.read_yes_no(verdict.verdict) == "no"
        and verdict.reason is not None
    ]


def _evaluate_conversation_from_model_output(
    model_output: str,
) -> schema.EvaluateConversationCoherenceResponse:
    try:
        dict_content = parsing_helpers.extract_json_content_or_raise(model_output)
        return schema.EvaluateConversationCoherenceResponse.model_validate(dict_content)
    except pydantic.ValidationError as e:
        LOGGER.warning(
            f"Failed to parse conversation coherence evaluation results from the LLM output: {model_output}, reason: {e}",
            exc_info=True,
        )
        raise e


def _score_from_verdicts(
    verdicts: List[schema.EvaluateConversationCoherenceResponse],
) -> float:
    return parsing_helpers.yes_share_of_readable_verdicts(
        [v.verdict for v in verdicts], metric_name="conversational_coherence"
    )


def _windows_to_grade(
    turns_windows: List[conversation_types.Conversation],
) -> List[conversation_types.Conversation]:
    """Keeps only the windows that end with an assistant reply carrying text.

    The judge is asked whether the last `assistant` message of a window is relevant to
    the turns preceding it. A window that ends with a `user` message - a thread that
    was never answered, or a user message no assistant message answered - has no such
    message, so grading it would score the user's own words as the agent's answer and
    would count as a window in the denominator of the score. The same holds for an
    assistant message that carries no text: a turn the agent answered with nothing -
    an agent call that only issued tool calls, or an empty completion - is not an
    answer to grade either, and grading it costs a judge call and scores the missing
    answer as incoherent.
    """
    graded = [
        window
        for window in turns_windows
        if window[-1]["role"] == "assistant"
        and conversation_helpers.message_has_text(window[-1])
    ]
    if not graded:
        raise ValueError("Conversation contains no assistant messages")
    return graded


def _has_retrieved_documents(
    conversation_sliding_window: conversation_types.Conversation,
) -> bool:
    """Whether any message in the window carries the documents it was generated from."""
    return any(message.get("context") for message in conversation_sliding_window)
