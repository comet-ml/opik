import json
from typing import List
from unittest import mock

import pytest

from opik import exceptions
from opik.evaluation.metrics.conversation import helpers as conversation_helpers
from opik.evaluation.metrics.conversation.llm_judges.conversational_coherence import (
    schema,
    templates,
)
from opik.evaluation.metrics.conversation.llm_judges.conversational_coherence.metric import (
    ConversationalCoherenceMetric,
)
from opik.evaluation.models import base_model


@pytest.fixture
def simple_conversation():
    return [
        {"role": "user", "content": "Hello!"},
        {"role": "assistant", "content": "Hi there! How can I help you?"},
        {"role": "user", "content": "What's the weather like?"},
        {
            "role": "assistant",
            "content": "I don't have real-time weather data, but I can help you find it.",
        },
    ]


@pytest.fixture
def irrelevant_conversation():
    return [
        {"role": "user", "content": "Hello!"},
        {"role": "assistant", "content": "Hi there! How can I help you?"},
        {"role": "user", "content": "What's the weather like?"},
        {"role": "assistant", "content": "I like cats."},  # Irrelevant
    ]


@pytest.fixture
def mock_model():
    model = mock.MagicMock(spec=base_model.OpikBaseModel)
    return model


def _assistant_message(content: str) -> dict:
    return {"role": "assistant", "content": content}


def _all_relevant_responses_side_effect(*args, **kwargs):
    response_format = kwargs.get("response_format")
    if response_format == schema.EvaluateConversationCoherenceResponse:
        return _assistant_message(json.dumps({"verdict": "yes", "reason": None}))
    elif response_format == schema.ScoreReasonResponse:
        return _assistant_message(
            json.dumps(
                {"reason": "The conversation successfully addressed user goals."}
            )
        )
    return _assistant_message("{}")


def test_score__with_all_relevant_responses(mock_model, simple_conversation):
    """Test scoring with all LLM responses being relevant."""

    # Mock model response to return yes as verdicts
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    metric = ConversationalCoherenceMetric(
        model=mock_model,
        name="test_coherence",
        include_reason=True,
        window_size=2,
        track=False,
    )
    # Call score method
    result = metric.score(conversation=simple_conversation)

    # With all responses relevant, the score should be 1.0
    assert result.name == "test_coherence"
    assert result.value == 1.0
    assert result.reason == "The conversation successfully addressed user goals."


@pytest.mark.asyncio
async def test_score__with_all_relevant_responses__async(
    mock_model, simple_conversation
):
    """Test scoring with all LLM responses being relevant."""
    # Mock model response to return yes as verdicts
    mock_model.agenerate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    metric = ConversationalCoherenceMetric(
        model=mock_model,
        name="test_coherence",
        include_reason=True,
        window_size=2,
        track=False,
    )
    # Call score method
    result = await metric.ascore(conversation=simple_conversation)

    # With all responses relevant, the score should be 1.0
    assert result.name == "test_coherence"
    assert result.value == 1.0
    assert result.reason == "The conversation successfully addressed user goals."


def _mixed_relevance_side_effect(*args, **kwargs):
    response_format = kwargs.get("response_format")
    messages = kwargs.get("messages") or []
    llm_input = "\n".join(m["content"] for m in messages)
    if response_format == schema.EvaluateConversationCoherenceResponse:
        # For the 2nd call (irrelevant response)
        if "I like cats" in llm_input:
            return _assistant_message(
                json.dumps(
                    {
                        "verdict": "no",
                        "reason": "The LLM response about liking cats is irrelevant to the weather question.",
                    }
                )
            )
        # For the 1st call (relevant response)
        return _assistant_message(json.dumps({"verdict": "yes", "reason": None}))
    elif response_format == schema.ScoreReasonResponse:
        return _assistant_message(
            json.dumps(
                {
                    "reason": "The score is 0.5 because one of the responses was irrelevant."
                }
            )
        )
    return _assistant_message("{}")


def test_score__with_mixed_relevance(mock_model, irrelevant_conversation):
    """Test scoring with a mix of relevant and irrelevant responses."""

    # Mock model response to alternate between yes and no
    mock_model.generate_chat_completion.side_effect = _mixed_relevance_side_effect

    metric = ConversationalCoherenceMetric(
        model=mock_model,
        name="test_coherence",
        include_reason=True,
        window_size=2,
        track=False,
    )
    # Call score method
    result = metric.score(conversation=irrelevant_conversation)

    # With half of the responses relevant, the score should be 0.5
    assert result.name == "test_coherence"
    assert result.value == 0.5
    assert (
        result.reason == "The score is 0.5 because one of the responses was irrelevant."
    )


@pytest.mark.asyncio
async def test_score__with_mixed_relevance__async(mock_model, irrelevant_conversation):
    """Test scoring with a mix of relevant and irrelevant responses."""
    # Mock model response to alternate between yes and no
    mock_model.agenerate_chat_completion.side_effect = _mixed_relevance_side_effect

    metric = ConversationalCoherenceMetric(
        model=mock_model,
        name="test_coherence",
        include_reason=True,
        window_size=2,
        track=False,
    )
    # Call score method
    result = await metric.ascore(conversation=irrelevant_conversation)

    # With half of the responses relevant, the score should be 0.5
    assert result.name == "test_coherence"
    assert result.value == 0.5
    assert (
        result.reason == "The score is 0.5 because one of the responses was irrelevant."
    )


def test_score_with_no_reason(mock_model):
    """Test scoring with include_reason=False."""
    conversation = [
        {"role": "user", "content": "Hello!"},
        {"role": "assistant", "content": "Hi there!"},
    ]

    # Create a new metric with include_reason=False
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    mock_model.generate_chat_completion.return_value = _assistant_message(
        json.dumps({"verdict": "yes", "reason": None})
    )

    result = metric.score(conversation=conversation)
    assert result.name == "conversational_coherence_score"
    assert result.value == 1.0
    assert result.reason is None


@pytest.mark.asyncio
async def test_score_with_no_reason__async(mock_model):
    """Test scoring with include_reason=False."""
    conversation = [
        {"role": "user", "content": "Hello!"},
        {"role": "assistant", "content": "Hi there!"},
    ]

    # Create a new metric with include_reason=False
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    mock_model.agenerate_chat_completion.return_value = _assistant_message(
        json.dumps({"verdict": "yes", "reason": None})
    )

    result = await metric.ascore(conversation=conversation)
    assert result.name == "conversational_coherence_score"
    assert result.value == 1.0
    assert result.reason is None


def test_score__with_model_validation_error_in_evaluation__raises_MetricComputationError(
    mock_model, simple_conversation
):
    """Test handling of validation errors in the evaluation response."""

    # Return invalid JSON to trigger validation error
    mock_model.generate_chat_completion.return_value = _assistant_message(
        json.dumps({"invalid_field": "This will cause a validation error"})
    )

    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        metric.score(conversation=simple_conversation)


@pytest.mark.asyncio
async def test_score__with_model_validation_error_in_evaluation__async(
    mock_model, simple_conversation
):
    """Test handling of validation errors in the evaluation response."""

    # Return invalid JSON to trigger validation error
    mock_model.agenerate_chat_completion.return_value = _assistant_message(
        json.dumps({"invalid_field": "This will cause a validation error"})
    )

    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        await metric.ascore(conversation=simple_conversation)


def test_score__empty_conversation__raises_MetricComputationError(mock_model):
    """Test scoring with an empty conversation."""
    conversation = [
        {"role": "unknown", "content": "Hello!"},
        {"role": "someone", "content": "Hi there!"},
    ]
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        metric.score(conversation=conversation)


@pytest.mark.asyncio
async def test_score__empty_conversation__raises_MetricComputationError__async(
    mock_model,
):
    """Test scoring with an empty conversation."""
    conversation = [
        {"role": "unknown", "content": "Hello!"},
        {"role": "someone", "content": "Hi there!"},
    ]
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        await metric.ascore(conversation=conversation)


def test_score__no_user_assistant_turns__raises_MetricComputationError(mock_model):
    """Test scoring with an empty conversation."""
    conversation = []
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        metric.score(conversation=conversation)


@pytest.mark.asyncio
async def test_score__no_user_assistant_turns__raises_MetricComputationError__async(
    mock_model,
):
    """Test scoring with an empty conversation."""
    conversation = []
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )
    with pytest.raises(exceptions.MetricComputationError):
        await metric.ascore(conversation=conversation)


@pytest.fixture
def grounded_conversation():
    return [
        {"role": "user", "content": "What is the overdraft fee?"},
        {
            "role": "assistant",
            "content": "It is 5% of the overdrawn amount.",
            "context": ["The overdraft fee is 5% of the overdrawn amount."],
        },
        {"role": "user", "content": "How long do I have to repay?"},
        {
            "role": "assistant",
            "content": "You can repay whenever you like.",
            "context": ["Customers must repay an overdraft within 30 days."],
        },
    ]


def _make_with_documents_side_effect():
    """First window judged relevant, second one not."""
    verdicts = iter(["yes", "no"])

    def side_effect(*args, **kwargs):
        response_format = kwargs.get("response_format")
        if response_format == schema.EvaluateConversationCoherenceResponse:
            verdict = next(verdicts)
            return _assistant_message(
                json.dumps(
                    {
                        "verdict": verdict,
                        "reason": None
                        if verdict == "yes"
                        else "Contradicts the documents.",
                    }
                )
            )
        elif response_format == schema.ScoreReasonResponse:
            return _assistant_message(
                json.dumps({"reason": "Because of the documents."})
            )
        return _assistant_message("{}")

    return side_effect


def test_score__messages_with_context__still_returns_one_coherence_score(
    mock_model, grounded_conversation
):
    """Documents are background for the judge; the metric still returns one score."""
    mock_model.generate_chat_completion.side_effect = _make_with_documents_side_effect()

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = metric.score(grounded_conversation)

    assert not isinstance(result, list)
    assert result.name == "conversational_coherence_score"
    assert result.value == 0.5  # one of two windows judged relevant

    used_formats = {
        call.kwargs.get("response_format")
        for call in mock_model.generate_chat_completion.call_args_list
    }
    assert schema.EvaluateConversationCoherenceResponse in used_formats


def test_score__messages_with_context__uses_the_with_documents_prompt(
    mock_model, grounded_conversation
):
    """The documents have to actually reach the judge."""
    mock_model.generate_chat_completion.side_effect = _make_with_documents_side_effect()

    ConversationalCoherenceMetric(model=mock_model, track=False).score(
        grounded_conversation
    )

    prompts = [
        call.kwargs["messages"][1]["content"]
        for call in mock_model.generate_chat_completion.call_args_list
        if call.kwargs.get("response_format")
        == schema.EvaluateConversationCoherenceResponse
    ]
    assert any("'context':" in prompt for prompt in prompts)
    assert any(
        "The overdraft fee is 5% of the overdrawn amount." in prompt
        for prompt in prompts
    )


def test_score__messages_without_context__uses_the_original_prompt(
    mock_model, simple_conversation
):
    """Without documents the metric behaves exactly as before."""
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = metric.score(simple_conversation)

    assert not isinstance(result, list)
    assert result.name == "conversational_coherence_score"
    prompts = [
        call.kwargs["messages"][0]["content"]
        for call in mock_model.generate_chat_completion.call_args_list
    ]
    assert not any("RETRIEVED DOCUMENTS" in prompt for prompt in prompts)


def test_prompts__context_only_where_it_is_asked_for():
    """Documents reach a prompt only when it opted in, never by stringifying messages."""
    conversation = [
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "5%.", "context": ["SECRET-DOC"]},
        {"role": "user", "content": "Thanks!"},
        {"role": "assistant", "content": "You are welcome."},
    ]
    window = conversation_helpers.extract_turns_windows_from_conversation(
        conversation=conversation, window_size=10
    )[-1]

    no_documents_prompt = templates.build_evaluate_conversation_messages(
        sliding_window=window
    )[1]["content"]
    assert "SECRET-DOC" not in no_documents_prompt

    # The context-aware prompt shows each message's documents next to that message.
    with_documents_prompt = (
        templates.build_evaluate_conversation_with_documents_messages(
            sliding_window=window
        )[1]["content"]
    )
    assert "SECRET-DOC" in with_documents_prompt
    assert "'context':" in with_documents_prompt


def _graded_window_prompts(calls) -> List[str]:
    """Prompts sent to grade a window, ignoring the call that writes the score reason."""
    return [
        call.kwargs["messages"][1]["content"]
        for call in calls
        if call.kwargs.get("response_format")
        == schema.EvaluateConversationCoherenceResponse
    ]


def test_score__unanswered_turn_at_the_start__grades_only_the_answered_windows(
    mock_model,
):
    """A window that ends with a user message has no assistant reply to grade.

    The judge-call count is the contract: reverting the guard costs an extra call per
    unanswered turn and lets those windows into the score denominator.
    """
    conversation = [
        {"role": "user", "content": "Hello?"},  # never answered
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "It is 5% of the overdrawn amount."},
        {"role": "user", "content": "How long do I have to repay?"},
        {"role": "assistant", "content": "You can repay whenever you like."},
    ]
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = metric.score(conversation=conversation)

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == 2  # three windows are extracted
    assert all("'role': 'assistant'" in prompt for prompt in prompts)
    assert result.value == 1.0


@pytest.mark.asyncio
async def test_score__unanswered_turn_at_the_start__grades_only_the_answered_windows__async(
    mock_model,
):
    conversation = [
        {"role": "user", "content": "Hello?"},
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "It is 5% of the overdrawn amount."},
        {"role": "user", "content": "How long do I have to repay?"},
        {"role": "assistant", "content": "You can repay whenever you like."},
    ]
    mock_model.agenerate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = await metric.ascore(conversation=conversation)

    prompts = _graded_window_prompts(
        mock_model.agenerate_chat_completion.call_args_list
    )
    assert len(prompts) == 2
    assert all("'role': 'assistant'" in prompt for prompt in prompts)
    assert result.value == 1.0


def test_score__alternating_thread__is_not_affected_by_the_guard(
    mock_model, simple_conversation
):
    """Every window of a fully answered thread is graded, as before."""
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    ConversationalCoherenceMetric(model=mock_model, track=False).score(
        conversation=simple_conversation
    )

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == len(
        conversation_helpers.extract_turns_windows_from_conversation(
            conversation=simple_conversation, window_size=10
        )
    )


def test_score__conversation_without_assistant_messages__raises_without_calling_the_model(
    mock_model,
):
    """Nothing to grade is reported as a failure, not scored as maximally incoherent."""
    conversation = [
        {"role": "user", "content": "Hello?"},
        {"role": "user", "content": "Anybody there?"},
    ]
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match="Conversation contains no assistant messages",
    ):
        metric.score(conversation=conversation)

    mock_model.generate_chat_completion.assert_not_called()


@pytest.mark.asyncio
async def test_score__conversation_without_assistant_messages__raises_without_calling_the_model__async(
    mock_model,
):
    conversation = [
        {"role": "user", "content": "Hello?"},
        {"role": "user", "content": "Anybody there?"},
    ]
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match="Conversation contains no assistant messages",
    ):
        await metric.ascore(conversation=conversation)

    mock_model.agenerate_chat_completion.assert_not_called()


def _judge_that_cannot_call_a_reply_with_no_text_coherent(*args, **kwargs):
    """The verdicts a real judge returns for a window it is shown.

    Keyed off the rendered window -- the way the existing helpers in this file
    answer a specific window -- because the verdict has to depend on what was
    asked: an assistant reply with no text cannot be called coherent, an answered
    window is coherent.
    """
    response_format = kwargs.get("response_format")
    if response_format == schema.EvaluateConversationCoherenceResponse:
        window = kwargs["messages"][1]["content"]
        answered = "content': ''" not in window
        return _assistant_message(
            json.dumps(
                {
                    "verdict": "yes" if answered else "no",
                    "reason": None if answered else "The assistant reply is empty.",
                }
            )
        )
    elif response_format == schema.ScoreReasonResponse:
        return _assistant_message(json.dumps({"reason": "One window was graded."}))
    return _assistant_message("{}")


def test_score__empty_assistant_reply__is_not_graded(mock_model):
    """A reply with no text is not an answer to grade.

    ``create_conversation_from_traces`` skips an assistant message only when the
    output transform returns ``None``, so a trace that returned an empty string --
    an agent turn that only issued tool calls, or an empty completion -- reaches
    this metric as a message whose content is ``""``. Grading that window costs a
    judge call and scores the missing answer as incoherent, dragging down the
    thread's score; the guard keeps only windows that end with an assistant reply
    carrying text, so the empty one disappears.
    """
    conversation = [
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "It is 5% of the overdrawn amount."},
        {"role": "user", "content": "How long do I have to repay?"},
        {"role": "assistant", "content": ""},  # a turn with no text
    ]
    mock_model.generate_chat_completion.side_effect = (
        _judge_that_cannot_call_a_reply_with_no_text_coherent
    )

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = metric.score(conversation=conversation)

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == 1
    assert "content': ''" not in prompts[0]
    assert result.name == "conversational_coherence_score"
    assert result.value == 1.0
    assert result.reason == "One window was graded."
    assert result.scoring_failed is False


@pytest.mark.asyncio
async def test_score__empty_assistant_reply__is_not_graded__async(mock_model):
    """The async path grades through the same guard as the sync one."""
    conversation = [
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "It is 5% of the overdrawn amount."},
        {"role": "user", "content": "How long do I have to repay?"},
        {"role": "assistant", "content": ""},  # a turn with no text
    ]
    mock_model.agenerate_chat_completion.side_effect = (
        _judge_that_cannot_call_a_reply_with_no_text_coherent
    )

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = await metric.ascore(conversation=conversation)

    prompts = _graded_window_prompts(
        mock_model.agenerate_chat_completion.call_args_list
    )
    assert len(prompts) == 1
    assert "content': ''" not in prompts[0]
    assert result.name == "conversational_coherence_score"
    assert result.value == 1.0
    assert result.reason == "One window was graded."
    assert result.scoring_failed is False


@pytest.mark.parametrize("empty_reply", ["", "   "])
def test_score__only_replies_without_text__raises_without_calling_the_model(
    mock_model, empty_reply
):
    """Every assistant reply without text: nothing to grade, so a failure.

    Reported the same way as a conversation with no assistant message at all:
    a 0.0 here reads as "the agent answered incoherently", a verdict on a reply
    the agent never gave.
    """
    conversation = [
        {"role": "user", "content": "Hello?"},
        {"role": "assistant", "content": empty_reply},
    ]
    # Answer every window, so the only thing that can stop the metric is the
    # guard itself -- not a judge that produced something unreadable.
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match="Conversation contains no assistant messages",
    ):
        metric.score(conversation=conversation)

    mock_model.generate_chat_completion.assert_not_called()


@pytest.mark.asyncio
@pytest.mark.parametrize("empty_reply", ["", "   "])
async def test_score__only_replies_without_text__raises_without_calling_the_model__async(
    mock_model, empty_reply
):
    """The async path reports the all-empty thread the same way."""
    conversation = [
        {"role": "user", "content": "Hello?"},
        {"role": "assistant", "content": empty_reply},
    ]
    mock_model.agenerate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )
    metric = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match="Conversation contains no assistant messages",
    ):
        await metric.ascore(conversation=conversation)

    mock_model.agenerate_chat_completion.assert_not_called()


def _punctuated_no_side_effect(*args, **kwargs):
    """A judge that drifts from the STRICTLY yes/no prompt with punctuation."""
    response_format = kwargs.get("response_format")
    if response_format == schema.EvaluateConversationCoherenceResponse:
        return _assistant_message(json.dumps({"verdict": "No.", "reason": None}))
    elif response_format == schema.ScoreReasonResponse:
        return _assistant_message(json.dumps({"reason": "The reply is off-topic."}))
    return _assistant_message("{}")


def test_score__punctuated_no_verdict__still_counts_as_irrelevant(mock_model):
    """A drifted verdict must not silently inflate the score.

    The prompt asks for STRICTLY ``yes``/``no`` but the schema accepts any
    string, and models drift. Before the shared normalizer, ``"No."`` passed
    the ``!= "no"`` comparison and a fully incoherent thread scored 1.0.
    """
    conversation = [
        {"role": "user", "content": "What is the overdraft fee?"},
        {"role": "assistant", "content": "I like cats."},
    ]
    mock_model.generate_chat_completion.side_effect = _punctuated_no_side_effect

    metric = ConversationalCoherenceMetric(model=mock_model, track=False)
    result = metric.score(conversation=conversation)

    assert result.name == "conversational_coherence_score"
    assert result.value == 0.0
    assert result.reason == "The reply is off-topic."
    assert result.scoring_failed is False


@pytest.mark.parametrize("window_size", [0, -1])
def test_init__non_positive_window_size__raises_ValueError(mock_model, window_size):
    """A window of no turns has no assistant reply to grade.

    Before the check, every window was ``[]`` and scoring failed later with an
    unrelated ``list index out of range``.
    """
    with pytest.raises(ValueError, match="window_size must be at least 1"):
        ConversationalCoherenceMetric(
            model=mock_model, track=False, window_size=window_size
        )

    mock_model.generate_chat_completion.assert_not_called()


def test_score__window_size_one__grades_each_reply_on_its_own_turn(
    mock_model, simple_conversation
):
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False, window_size=1
    ).score(conversation=simple_conversation)

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == 2
    assert "Hello!" in prompts[0]
    assert "Hello!" not in prompts[1]
    assert "What's the weather like?" in prompts[1]


def test_score__consecutive_assistant_messages__final_reply_is_graded(mock_model):
    conversation = [
        {"role": "user", "content": "What is the capital of France?"},
        {"role": "assistant", "content": "Let me check."},
        {"role": "assistant", "content": "The capital of France is Paris."},
    ]
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    result = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False, window_size=1
    ).score(conversation=conversation)

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == 1
    assert "Let me check." in prompts[0]
    assert "The capital of France is Paris." in prompts[0]
    assert result.value == 1.0


def test_score__empty_first_assistant_message__later_reply_is_graded(mock_model):
    conversation = [
        {"role": "user", "content": "What is the capital of France?"},
        {"role": "assistant", "content": ""},
        {"role": "assistant", "content": "The capital of France is Paris."},
    ]
    mock_model.generate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    result = ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False, window_size=1
    ).score(conversation=conversation)

    prompts = _graded_window_prompts(mock_model.generate_chat_completion.call_args_list)
    assert len(prompts) == 1
    assert "The capital of France is Paris." in prompts[0]
    assert result.value == 1.0


@pytest.mark.asyncio
async def test_score__empty_first_assistant_message__later_reply_is_graded__async(
    mock_model,
):
    conversation = [
        {"role": "user", "content": "What is the capital of France?"},
        {"role": "assistant", "content": ""},
        {"role": "assistant", "content": "The capital of France is Paris."},
    ]
    mock_model.agenerate_chat_completion.side_effect = (
        _all_relevant_responses_side_effect
    )

    result = await ConversationalCoherenceMetric(
        model=mock_model, include_reason=False, track=False, window_size=1
    ).ascore(conversation=conversation)

    prompts = _graded_window_prompts(
        mock_model.agenerate_chat_completion.call_args_list
    )
    assert len(prompts) == 1
    assert "The capital of France is Paris." in prompts[0]
    assert result.value == 1.0
