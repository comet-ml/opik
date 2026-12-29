import os

from openai import OpenAI
from opik import flush_tracker
from opik.integrations.openai import track_openai

# export DASHSCOPE_API_KEY="<your Alibaba Cloud Model Studio API key>"
# For a Beijing account, use base_url="https://dashscope.aliyuncs.com/compatible-mode/v1" instead.
client = OpenAI(
    api_key=os.environ["DASHSCOPE_API_KEY"],
    base_url="https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
)
client = track_openai(client, project_name="qwen-tracing-example")

response = client.chat.completions.create(
    model="qwen-plus",
    messages=[{"role": "user", "content": "Explain observability in one sentence."}],
)

print(response.choices[0].message.content)

flush_tracker()
