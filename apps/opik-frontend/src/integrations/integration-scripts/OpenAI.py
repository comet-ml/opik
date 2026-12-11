import os

from openai import OpenAI
from opik import configure  # HIGHLIGHTED_LINE
from opik.integrations.openai import track_openai  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["OPENAI_API_KEY"] = "your-api-key-here"

openai_client = track_openai(OpenAI())  # HIGHLIGHTED_LINE

prompt = "In one sentence, why do AI agents need tracing?"
response = openai_client.chat.completions.create(
    model="gpt-4o-mini",
    messages=[{"role": "user", "content": prompt}],
)

print("Question:", prompt)
print("Answer:", response.choices[0].message.content)
