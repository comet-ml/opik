import pytest

from opik.evaluation.metrics.conversation.heuristics.knowledge_retention.metric import (
    KnowledgeRetentionMetric,
)

FACTS_THEN_QUESTION = (
    "I am vegan and allergic to peanuts. Can you plan my dinners for the week?"
)


def _conversation(first_user_turn: str, final_reply: str):
    return [
        {"role": "user", "content": first_user_turn},
        {"role": "assistant", "content": "Sure, happy to help."},
        {"role": "user", "content": "Thanks."},
        {"role": "assistant", "content": final_reply},
    ]


def test_knowledge_retention__facts_and_question_in_one_turn__facts_are_extracted():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        _conversation(FACTS_THEN_QUESTION, "Here is a vegan plan, peanut free.")
    )

    reference_terms = set(result.metadata["reference_terms"])
    assert {"vegan", "allergic", "peanuts"} <= reference_terms
    assert not {"plan", "dinners", "week"} & reference_terms


def test_knowledge_retention__assistant_forgets_facts_from_mixed_turn__scores_zero():
    metric = KnowledgeRetentionMetric(track=False)

    forgets = metric.score(
        _conversation(
            FACTS_THEN_QUESTION,
            "Monday: chicken parmesan. Tuesday: beef lasagna. Wednesday: peanut noodles.",
        )
    )
    remembers = metric.score(
        _conversation(
            FACTS_THEN_QUESTION,
            "All dishes are vegan and peanut free since you are allergic to peanuts.",
        )
    )

    assert forgets.value == 0.0
    assert remembers.value > forgets.value


def test_knowledge_retention__request_sentence_on_its_own_line__dropped():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        _conversation(
            "My router is a Netgear Nighthawk\nplease reset its password",
            "Your Netgear Nighthawk is reset.",
        )
    )

    reference_terms = set(result.metadata["reference_terms"])
    assert {"router", "netgear", "nighthawk"} <= reference_terms
    assert not {"reset", "password"} & reference_terms


def test_knowledge_retention__statement_containing_a_request_word__kept_as_fact():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        _conversation("My flight to Lisbon is on 3 May.", "Enjoy Paris in June.")
    )

    assert {"flight", "lisbon"} <= set(result.metadata["reference_terms"])


@pytest.mark.parametrize(
    "request_turn",
    [
        "I need a summary of my savings account.",
        "We want a refund for the Netgear order.",
        "Please tell me my Netgear Nighthawk serial number.",
        "Can you check my Netgear order",
    ],
)
def test_knowledge_retention__request_only_turn__still_has_no_facts(request_turn):
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        [
            {"role": "user", "content": request_turn},
            {"role": "assistant", "content": "Done."},
        ]
    )

    assert result.reason == "No facts to retain"
    assert result.value == 1.0


def test_knowledge_retention__request_word_inside_a_fact_sentence__not_a_fact():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        _conversation("Italian food, please, and nothing spicy.", "Italian it is.")
    )

    reference_terms = set(result.metadata["reference_terms"])
    assert "italian" in reference_terms
    assert "please" not in reference_terms
