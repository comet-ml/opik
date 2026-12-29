import os

import anthropic
from opik import configure  # HIGHLIGHTED_LINE
from opik.integrations.anthropic import track_anthropic  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["ANTHROPIC_API_KEY"] = "your-api-key-here"

anthropic_client = anthropic.Anthropic()
anthropic_client = track_anthropic(anthropic_client)  # HIGHLIGHTED_LINE

prompt = "In one sentence, why do AI agents need tracing?"
response = anthropic_client.messages.create(
    model="claude-sonnet-4-6",
    max_tokens=1024,
    messages=[{"role": "user", "content": prompt}],
)

print("Question:", prompt)
print("Answer:", response.content[0].text)
