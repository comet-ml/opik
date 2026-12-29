import os

from openai import OpenAI
from opik import flush_tracker
from opik.integrations.openai import track_openai

# export MOONSHOT_API_KEY="<your Moonshot AI API key>"
# For a China account, use base_url="https://api.moonshot.cn/v1" instead.
client = OpenAI(
    api_key=os.environ["MOONSHOT_API_KEY"],
    base_url="https://api.moonshot.ai/v1",
)
client = track_openai(client, project_name="kimi-tracing-example")

response = client.chat.completions.create(
    model="kimi-k2.5",
    messages=[{"role": "user", "content": "Explain observability in one sentence."}],
)

print(response.choices[0].message.content)

flush_tracker()
