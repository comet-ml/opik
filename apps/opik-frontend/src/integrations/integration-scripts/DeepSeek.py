from openai import OpenAI
from opik import configure  # HIGHLIGHTED_LINE
from opik.integrations.openai import track_openai  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# Create the OpenAI client that points to DeepSeek API
client = OpenAI(
    base_url="https://api.deepseek.com",
    # api_key="<DeepSeek API Key>",
)

# Wrap your OpenAI client to track all calls to Opik
client = track_openai(client)  # HIGHLIGHTED_LINE

# Call the API
prompt = "In one sentence, why do AI agents need tracing?"
response = client.chat.completions.create(
    model="deepseek-chat",
    messages=[
        {"role": "system", "content": "You are a helpful assistant"},
        {"role": "user", "content": prompt},
    ],
    stream=False,
)

print("Question:", prompt)
print("Answer:", response.choices[0].message.content)
