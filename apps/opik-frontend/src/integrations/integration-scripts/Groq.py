import os

import litellm
from litellm.integrations.opik.opik import OpikLogger  # HIGHLIGHTED_LINE
from opik import configure  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["GROQ_API_KEY"] = "your-api-key-here"

litellm.callbacks = [OpikLogger()]  # HIGHLIGHTED_LINE
response = litellm.completion(
    model="groq/openai/gpt-oss-20b",
    messages=[{"role": "user", "content": "Write a haiku about AI engineering."}],
)
print(response.choices[0].message.content)
