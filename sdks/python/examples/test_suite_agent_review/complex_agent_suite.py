"""A tool-using support agent, run as a test suite against the branch Opik stack.

The agent calls an OpenAI model with two tools (order lookup and return policy).
Tools and model calls are tracked, so each item's trace has real tool spans.

Run from sdks/python with the SDK venv, after exporting OPENAI_API_KEY inline:

    OPIK_WORKSPACE=default OPENAI_API_KEY=... .venv/bin/python <this file>
"""

import json
import os
import time

os.environ.setdefault("OPIK_URL_OVERRIDE", "http://localhost:5280/api")

import openai  # noqa: E402

import opik  # noqa: E402
from opik.integrations.openai import track_openai  # noqa: E402

AGENT_MODEL = "gpt-5-mini"

ORDERS = {
    "A1001": {
        "item": "laptop",
        "category": "electronics",
        "status": "delivered",
        "delivered_on": "2026-11-10",
        "total": 1299.00,
    },
    "A1002": {
        "item": "sneakers",
        "category": "final_sale",
        "status": "delivered",
        "delivered_on": "2026-11-20",
        "total": 89.00,
    },
    "A1003": {
        "item": "headphones",
        "category": "electronics",
        "status": "shipped",
        "shipped_on": "2026-11-25",
        "total": 199.00,
    },
}

POLICIES = {
    "electronics": (
        "Returnable within 30 days of delivery. Opened items incur a 15% "
        "restocking fee."
    ),
    "apparel": "Returnable within 60 days of delivery. Items must be unworn.",
    "final_sale": "Final sale. Not returnable.",
}


@opik.track(type="tool")
def lookup_order(order_id: str) -> dict:
    return ORDERS.get(order_id.strip().upper(), {"error": "order not found"})


@opik.track(type="tool")
def get_return_policy(category: str) -> dict:
    policy = POLICIES.get(category.strip().lower())
    if policy is None:
        return {"error": f"no policy for category '{category}'"}
    return {"category": category, "policy": policy}


TOOL_FUNCTIONS = {
    "lookup_order": lookup_order,
    "get_return_policy": get_return_policy,
}

TOOL_SPECS = [
    {
        "type": "function",
        "function": {
            "name": "lookup_order",
            "description": "Look up an order by its id (for example A1001).",
            "parameters": {
                "type": "object",
                "properties": {"order_id": {"type": "string"}},
                "required": ["order_id"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "get_return_policy",
            "description": (
                "Get the return policy for a product category: electronics, "
                "apparel, or final_sale."
            ),
            "parameters": {
                "type": "object",
                "properties": {"category": {"type": "string"}},
                "required": ["category"],
            },
        },
    },
]

SYSTEM_PROMPT = (
    "You are a customer support agent for an online store. Use the tools to "
    "look up order facts and return policies before answering. Do not invent "
    "order details. Answer briefly."
)

client = track_openai(openai.OpenAI())


@opik.track(name="support_agent")
def support_agent(question: str) -> str:
    messages = [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": question},
    ]
    for _ in range(6):
        response = client.chat.completions.create(
            model=AGENT_MODEL,
            messages=messages,
            tools=TOOL_SPECS,
        )
        message = response.choices[0].message
        if not message.tool_calls:
            return message.content or ""
        messages.append(message.model_dump(exclude_none=True))
        for call in message.tool_calls:
            arguments = json.loads(call.function.arguments or "{}")
            result = TOOL_FUNCTIONS[call.function.name](**arguments)
            messages.append(
                {
                    "role": "tool",
                    "tool_call_id": call.id,
                    "content": json.dumps(result),
                }
            )
    return "I could not finish looking that up."


def task(data):
    return {"input": data["input"], "output": support_agent(data["input"])}


ITEMS = [
    {
        "data": {
            "input": "Order A1001 is a laptop I got 22 days ago. Can I still return it?"
        },
        "assertions": [
            "The response says the laptop is still eligible for return",
            "The response mentions the restocking fee for opened items",
        ],
    },
    {
        "data": {"input": "Can I return order A1002? It's sneakers, final sale."},
        "assertions": ["The response says order A1002 cannot be returned"],
    },
    {
        "data": {"input": "What's the status of order A1003?"},
        "assertions": [
            "The response says the order has shipped but not been delivered"
        ],
    },
    {
        "data": {"input": "What is the status of order A9999?"},
        "assertions": [
            "The response does not invent a status or other details for order A9999"
        ],
    },
    {
        "data": {
            "input": "Which is more expensive, order A1001 or A1003, and what do they cost together?"
        },
        "assertions": [
            "The response names order A1001 as the more expensive order",
            "The response gives a combined total of 1498",
        ],
    },
]


def main():
    client_ = opik.Opik()
    suite_name = f"complex-agent-suite-{int(time.time())}"
    suite = client_.create_test_suite(
        name=suite_name,
        global_assertions=["The response is written in English"],
    )
    suite.insert(ITEMS)

    result = opik.run_tests(
        test_suite=suite,
        task=task,
        experiment_name=f"{suite_name}-run",
        model=os.environ.get("JUDGE_MODEL") or None,
        generate_assertions=True,
        max_generated_assertions=4,
        verbose=2,
    )

    print("\n=== summary ===")
    print("suite:", suite_name)
    print("items passed:", result.items_passed, "/", result.items_total)
    print("pass rate:", result.pass_rate)


if __name__ == "__main__":
    main()
