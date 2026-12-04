import pytest

from opik.evaluation.metrics.conversation.heuristics.knowledge_retention import (
    metric as knowledge_retention_metric,
)


def _score_single_turn(user_turn: str):
    metric = knowledge_retention_metric.KnowledgeRetentionMetric(track=False)
    return metric.score(
        [
            {"role": "user", "content": user_turn},
            {"role": "assistant", "content": "Sure, I can help with that."},
        ]
    )


@pytest.mark.parametrize(
    "user_turn, expected_facts",
    [
        ("My flight to Lisbon is on 3 May.", {"flight", "lisbon"}),
        ("May 3 is my birthday.", {"birthday"}),
        ("I'm vegan, may I have a menu?", {"vegan"}),
        ("I'm vegan, can you plan my dinners?", {"vegan"}),
        ("My budget is 50 dollars, what can I get?", {"budget", "dollars"}),
        ("I live in Berlin; please book a hotel nearby.", {"live", "berlin"}),
        ("I moved to Berlin, which is cold.", {"moved", "berlin", "cold"}),
        (
            "Good morning! My laptop is a ThinkPad. Can you fix it?",
            {"laptop", "thinkpad"},
        ),
    ],
)
def test_knowledge_retention__facts_next_to_requests__kept(user_turn, expected_facts):
    result = _score_single_turn(user_turn)

    assert set(result.metadata["reference_terms"]) == expected_facts


@pytest.mark.parametrize(
    "user_turn",
    [
        "Hello there. I need a refund for my order.",
        "Hello, I need a refund for my order.",
        "Thanks! Please continue.",
        "May I see my itinerary.",
        "What is my warranty status, and when does it expire?",
        "Can you, as my nutritionist, plan my dinners?",
        "Italian food, please.",
        "I'm vegan, right?",
        "Honestly I need a refund, can you help?",
    ],
)
def test_knowledge_retention__requests_and_greetings_only__no_facts(user_turn):
    result = _score_single_turn(user_turn)

    assert result.reason == "No facts to retain"
