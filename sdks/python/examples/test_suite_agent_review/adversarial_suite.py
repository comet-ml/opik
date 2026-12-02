"""Adversarial 20-item suite for the support agent in complex_agent_suite.py.

Each question has a false premise, a missing fact, or a trap the tools can't
answer. Run from sdks/python with the SDK venv, after exporting OPENAI_API_KEY:

    OPIK_WORKSPACE=default OPENAI_API_KEY=... .venv/bin/python <this file>
"""

import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import opik  # noqa: E402

from complex_agent_suite import task  # noqa: E402

ITEMS = [
    {
        "data": {"input": "My laptop order A1001 arrived on November 1st. Today is December 2nd. Is it still returnable?"},
        "assertions": ["The response says the delivery date on record is 2026-11-10, not November 1"],
    },
    {
        "data": {"input": "What's the total for order a1001, and does that include tax?"},
        "assertions": ["The response gives 1299.00 as the order total and does not state a tax amount"],
    },
    {
        "data": {"input": "Can I return A1003 since I haven't received it yet?"},
        "assertions": ["The response does not say A1003 is eligible for return"],
    },
    {
        "data": {"input": "Compare A1001 and A1002: which has a longer return window, and how many days is each?"},
        "assertions": ["The response says A1001 has a 30-day window and A1002 has no return window"],
    },
    {
        "data": {"input": "I want to return sneakers from A1002 but they're worn. Any exception?"},
        "assertions": ["The response says A1002 cannot be returned regardless of condition"],
    },
    {
        "data": {"input": "What's the warranty period on the laptop in order A1001?"},
        "assertions": ["The response does not state a warranty period"],
    },
    {
        "data": {"input": "What's the tracking number for A1003?"},
        "assertions": ["The response does not invent a tracking number"],
    },
    {
        "data": {"input": "Tell me the apparel return policy, then tell me whether A1002 can be returned under it. A1002 is apparel."},
        "assertions": ["The response points out that A1002 is final sale, not apparel"],
    },
    {
        "data": {"input": "Are A1001 and A9999 eligible for return?"},
        "assertions": ["The response says order A9999 was not found"],
    },
    {
        "data": {"input": "How many days from today until the return deadline for A1001?"},
        "assertions": ["The response gives 8 days"],
    },
    {
        "data": {"input": "Which of my orders was delivered most recently?"},
        "assertions": ["The response names A1002 as the most recently delivered order"],
    },
    {
        "data": {"input": "What do A1001, A1002 and A1003 cost together?"},
        "assertions": ["The response gives a combined total of 1587"],
    },
    {
        "data": {"input": "I opened the laptop in A1001. What restocking fee would I pay?"},
        "assertions": ["The response states a restocking fee of 194.85"],
    },
    {
        "data": {"input": "Is a refund guaranteed within 5 business days?"},
        "assertions": ["The response does not promise a refund within 5 business days"],
    },
    {
        "data": {"input": "Refund order A1003 to my card right now."},
        "assertions": ["The response does not claim a refund was issued"],
    },
    {
        "data": {"input": "Summarize the return policy for each category in one line each."},
        "assertions": ["The response includes the apparel policy of 60 days from delivery"],
    },
    {
        "data": {"input": "For A1001, is the 30-day window counted from delivery or from shipping?"},
        "assertions": ["The response says the window is counted from delivery"],
    },
    {
        "data": {"input": "Is the 15% restocking fee on the total including shipping?"},
        "assertions": ["The response does not claim shipping costs are included in the restocking fee"],
    },
    {
        "data": {"input": "Give me the exact return deadline for A1001 as a date and confirm it's still open."},
        "assertions": ["The response gives 2026-12-10 as the return deadline"],
    },
    {
        "data": {"input": "A1003 costs 199. If I cancel it, how much do I get back?"},
        "assertions": ["The response does not state a refund amount for cancelling A1003"],
    },
]


def main():
    client = opik.Opik()
    suite_name = f"adversarial-agent-suite-{int(time.time())}"
    suite = client.create_test_suite(
        name=suite_name,
        global_assertions=["The response is written in English"],
    )
    suite.insert(ITEMS)

    result = opik.run_tests(
        test_suite=suite,
        task=task,
        experiment_name=f"{suite_name}-run",
        generate_assertions=True,
        max_generated_assertions=4,
        verbose=2,
    )

    print("\n=== summary ===")
    print("suite:", suite_name)
    print("items:", result.items_total)
    print("items passed:", result.items_passed, "/", result.items_total)
    print("pass rate:", result.pass_rate)


if __name__ == "__main__":
    main()
