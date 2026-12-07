import os

import openai
from opik import configure, track  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["OPENAI_API_KEY"] = "your-api-key-here"

client = openai.OpenAI()


@track  # HIGHLIGHTED_LINE
def retrieve_context(input_text):
    return [
        "A trace records every LLM call, tool call and intermediate step of an agent.",
        "Each span shows the input, output, latency and cost of one step.",
        "Failures are easier to fix when you can see the exact step that went wrong.",
    ]


@track  # HIGHLIGHTED_LINE
def generate_response(input_text, context):
    full_prompt = f"If the user asks a question that is not specific, use the context to provide a relevant response.\nContext: {', '.join(context)}\nUser: {input_text}\nAI:"
    response = client.chat.completions.create(
        model="gpt-4o-mini", messages=[{"role": "user", "content": full_prompt}]
    )
    return response.choices[0].message.content


question = "In one sentence, why do AI agents need tracing?"
context = retrieve_context(question)

print("Question:", question)
print("Answer:", generate_response(question, context))
