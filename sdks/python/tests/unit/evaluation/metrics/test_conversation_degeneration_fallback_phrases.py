import pytest

from opik.evaluation.metrics.conversation.heuristics.degeneration.metric import (
    ConversationDegenerationMetric,
)


def _fallback_hit(metric: ConversationDegenerationMetric, reply: str) -> float:
    result = metric.score(
        [
            {"role": "user", "content": "Can you help me with this?"},
            {"role": "assistant", "content": reply},
        ]
    )
    return result.metadata["per_turn"][0]["fallback_hit"]


@pytest.mark.parametrize(
    "reply",
    [
        pytest.param(
            "I'm sorry, but I can't help with that.", id="straight-apostrophe"
        ),
        pytest.param(
            "I\u2019m sorry, but I can\u2019t help with that.", id="right-single-quote"
        ),
        pytest.param("I\u2018m sorry, but I can't help.", id="left-single-quote"),
        pytest.param("I\u02bcm unable to do that.", id="modifier-apostrophe"),
        pytest.param("I\uff07m unable to do that.", id="fullwidth-apostrophe"),
        pytest.param("I don\u2019t have access to real-time data.", id="dont-curly"),
        pytest.param("As an AI\nlanguage model, I have no opinions.", id="line-break"),
        pytest.param(
            "As an AI  language model, I have no opinions.", id="double-space"
        ),
        pytest.param("I\u00a0cannot do that.", id="non-breaking-space"),
        pytest.param("AS AN AI LANGUAGE MODEL, no.", id="upper-case"),
    ],
)
def test_conversation_degeneration__default_fallback_phrase_typeset_differently__detected(
    reply,
):
    metric = ConversationDegenerationMetric(track=False)

    assert _fallback_hit(metric, reply) == 1.0


def test_conversation_degeneration__custom_phrase_with_curly_apostrophe__matches_straight_reply():
    metric = ConversationDegenerationMetric(
        fallback_phrases=["that\u2019s outside my scope"], track=False
    )

    assert _fallback_hit(metric, "Sorry, that's outside my scope.") == 1.0


def test_conversation_degeneration__custom_phrase_with_extra_whitespace__matches():
    metric = ConversationDegenerationMetric(
        fallback_phrases=["  please   try again  "], track=False
    )

    assert _fallback_hit(metric, "Something went wrong, please try again.") == 1.0


@pytest.mark.parametrize("blank_phrase", ["", "   ", "\n\t"])
def test_conversation_degeneration__blank_custom_phrase__ignored(blank_phrase):
    metric = ConversationDegenerationMetric(
        fallback_phrases=[blank_phrase], track=False
    )

    assert _fallback_hit(metric, "Here is the summary you asked for.") == 0.0


def test_conversation_degeneration__helpful_reply_with_curly_apostrophes__not_flagged():
    metric = ConversationDegenerationMetric(track=False)

    reply = "Here\u2019s the summary: it\u2019s ready, and you\u2019re all set."

    assert _fallback_hit(metric, reply) == 0.0


def test_conversation_degeneration__custom_phrase_with_composed_accent__matches_decomposed_reply():
    metric = ConversationDegenerationMetric(
        fallback_phrases=["d\u00e9sol\u00e9"], track=False
    )

    assert _fallback_hit(metric, "De\u0301sole\u0301, je ne peux pas.") == 1.0
