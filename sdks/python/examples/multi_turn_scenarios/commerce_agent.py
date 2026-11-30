"""The commerce agent, as it runs in production."""

import anthropic
import opik
from opik.integrations.anthropic import track_anthropic

import shop_tools

MODEL = "claude-opus-5-5"
SYSTEM_PROMPT = (
    "You are the shopping assistant of a supermarket. Use search_products "
    "before you talk about a product, and only mention products that it "
    "returns. Ask the user to confirm before you call add_to_basket."
)

TOOLS = [
    {
        "name": "search_products",
        "description": "Search the catalog. Returns products with their stock.",
        "input_schema": {
            "type": "object",
            "properties": {"query": {"type": "string"}},
            "required": ["query"],
        },
    },
    {
        "name": "add_to_basket",
        "description": "Add a product to the user's basket.",
        "input_schema": {
            "type": "object",
            "properties": {"product": {"type": "string"}},
            "required": ["product"],
        },
    },
    {
        "name": "get_basket",
        "description": "Get the products in the user's basket.",
        "input_schema": {"type": "object", "properties": {}},
    },
]
TOOL_FUNCTIONS = {
    "search_products": shop_tools.search_products,
    "add_to_basket": shop_tools.add_to_basket,
    "get_basket": shop_tools.get_basket,
}


class SessionStore:
    """Conversation memory for each thread. Production keeps it in Redis."""

    def __init__(self):
        self._sessions: dict[str, list] = {}

    def __contains__(self, thread_id: str) -> bool:
        return thread_id in self._sessions

    def start(self, thread_id: str, history: list) -> None:
        self._sessions[thread_id] = list(history)

    def load(self, thread_id: str) -> list:
        return self._sessions.setdefault(thread_id, [])


sessions = SessionStore()
client = track_anthropic(anthropic.Anthropic())


@opik.track
def commerce_agent(message: str, thread_id: str) -> str:
    messages = sessions.load(thread_id)
    messages.append({"role": "user", "content": message})

    while True:
        response = client.messages.create(
            model=MODEL,
            max_tokens=16000,
            system=SYSTEM_PROMPT,
            tools=TOOLS,
            messages=messages,
        )
        messages.append({"role": "assistant", "content": response.content})

        if response.stop_reason != "tool_use":
            return "".join(b.text for b in response.content if b.type == "text")

        messages.append(
            {
                "role": "user",
                "content": [
                    {
                        "type": "tool_result",
                        "tool_use_id": block.id,
                        "content": str(TOOL_FUNCTIONS[block.name](**block.input)),
                    }
                    for block in response.content
                    if block.type == "tool_use"
                ],
            }
        )
