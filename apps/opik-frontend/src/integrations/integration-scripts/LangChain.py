import os

from langchain.prompts import PromptTemplate
from langchain_openai import OpenAI
from opik import configure  # HIGHLIGHTED_LINE
from opik.integrations.langchain import OpikTracer  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["OPENAI_API_KEY"] = "your-api-key-here"

opik_tracer = OpikTracer()  # HIGHLIGHTED_LINE
llm = OpenAI(
    temperature=0,
    callbacks=[opik_tracer],  # HIGHLIGHTED_LINE
)

prompt_template = PromptTemplate(
    input_variables=["topic"], template="In one sentence, why do {topic} need tracing?"
)
llm_chain = prompt_template | llm

answer = llm_chain.invoke(
    {"topic": "AI agents"},
    callbacks=[opik_tracer],  # HIGHLIGHTED_LINE
)

print("Question:", prompt_template.format(topic="AI agents"))
print("Answer:", answer.strip())
