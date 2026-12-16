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


@pytest.mark.parametrize(
    "request_turn",
    [
        "I need a summary of my savings account.",
        "We want a refund for the Netgear order.",
        "Please tell me my Netgear Nighthawk serial number.",
        "Can you check my Netgear order",
        "Hello, I need a refund for my order",
        "I'll need a summary of my savings account.",
        "I\u2019ll need a summary of my savings account.",
        "We'll want the Netgear order cancelled.",
        "Hi there. I need a refund for my order.",
        "Hello there. I need a refund for my order.",
        "Thanks! Please continue.",
        "May I see my itinerary.",
        "Thanks, may I ask for the menu.",
        "What is my warranty status, and when does it expire?",
        "Can you, as my nutritionist, plan my dinners?",
        "Italian food, please.",
        "I'm vegan, right?",
        "Honestly I need a refund, can you help?",
        "Also, can you add bread?",
        "Sorry, can you repeat that?",
        "Actually, can you change it to Friday?",
        "Quick question, what is my balance?",
        "One more thing, can you add bread?",
        "Great, please send it.",
        "Honestly, can you help?",
        "Thank you so much. Can you plan my dinners?",
        "Hello again. I need a refund.",
        "Hello everyone. Can you help?",
        "If possible, can you add bread?",
        "When you get a chance, please send it.",
        "Just wondering, what is my balance?",
        "In that case, can you cancel it?",
        "Following up, can you send the invoice?",
        "Real quick, can you check my order?",
        "Perfect, can you book it?",
        "As a vegan, can you plan dinners?",
        "So may I have the menu.",
        "And may we get the bill.",
        "Now may I ask for a refund.",
        "Then may we proceed with the booking.",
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


def test_knowledge_retention__statement_and_request_on_separate_lines__statement_kept():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        _conversation(
            "My account is with Acme Bank.\nI need my statement for November.",
            "Your Acme Bank statement is attached.",
        )
    )

    reference_terms = set(result.metadata["reference_terms"])
    assert {"account", "acme", "bank"} <= reference_terms
    assert "november" not in reference_terms


@pytest.mark.parametrize(
    "filler_turn",
    [
        "Ok. Can you add bread?",
        "Yes. Please continue.",
        "Hello there. I need a refund for my order.",
        "Sorry, can you repeat that?",
    ],
)
def test_knowledge_retention__turns_without_fact_words__do_not_use_up_the_window(
    filler_turn,
):
    metric = KnowledgeRetentionMetric(track=False)
    conversation = []
    for _ in range(5):
        conversation.append({"role": "user", "content": filler_turn})
        conversation.append({"role": "assistant", "content": "Done."})
    conversation.append({"role": "user", "content": "I am allergic to peanuts."})
    conversation.append({"role": "assistant", "content": "Try the peanut sauce."})

    result = metric.score(conversation)

    assert result.value == 0.0
    assert {"allergic", "peanuts"} <= set(result.metadata["reference_terms"])


@pytest.mark.parametrize(
    "user_turn, expected_facts",
    [
        ("My flight to Lisbon is on 3 May.", {"flight", "lisbon"}),
        ("May 3 is my birthday.", {"birthday"}),
        ("In May I moved to Berlin.", {"moved", "berlin"}),
        ("Since May we have been vegan.", {"since", "been", "vegan"}),
        ("Last May we moved to Lisbon.", {"last", "moved", "lisbon"}),
        ("On 3 May I fly to Lisbon.", {"lisbon"}),
        ("On 3rd May I fly to Lisbon.", {"lisbon"}),
        ("After May we moved to Lisbon.", {"after", "moved", "lisbon"}),
        ("For my trip to Lisbon, can you suggest hotels?", {"trip", "lisbon"}),
        ("Peanuts make me sick, can you avoid them?", {"peanuts", "make", "sick"}),
        ("I'm vegan, may I have a menu?", {"vegan"}),
        ("I'm vegan, can you plan my dinners?", {"vegan"}),
        ("Also, my daughter is vegan, can you plan dinners?", {"daughter", "vegan"}),
        ("My budget is 50 dollars, what can I get?", {"budget", "dollars"}),
        ("I live in Berlin; please book a hotel nearby.", {"live", "berlin"}),
        ("I moved to Berlin, which is cold.", {"moved", "berlin", "cold"}),
        (
            "Good morning! My laptop is a ThinkPad. Can you fix it?",
            {"laptop", "thinkpad"},
        ),
        ("Thanks! My flight is to Lisbon.", {"thanks", "flight", "lisbon"}),
    ],
)
def test_knowledge_retention__facts_next_to_requests__kept(user_turn, expected_facts):
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        [
            {"role": "user", "content": user_turn},
            {"role": "assistant", "content": "Sure, I can help with that."},
        ]
    )

    assert set(result.metadata["reference_terms"]) == expected_facts


def test_knowledge_retention__lead_in_before_a_request__not_a_fact():
    metric = KnowledgeRetentionMetric(track=False)

    result = metric.score(
        [
            {"role": "user", "content": "I am allergic to peanuts."},
            {"role": "assistant", "content": "Noted."},
            {"role": "user", "content": "Also, can you suggest a dessert?"},
            {
                "role": "assistant",
                "content": "Here is a dessert without peanuts, since you are allergic.",
            },
        ]
    )

    assert result.value == 1.0
    assert set(result.metadata["reference_terms"]) == {"allergic", "peanuts"}
