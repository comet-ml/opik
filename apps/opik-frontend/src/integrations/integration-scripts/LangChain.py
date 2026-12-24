import os

from langchain_core.prompts import PromptTemplate
from langchain_openai import ChatOpenAI
from opik import configure  # HIGHLIGHTED_LINE
from opik.integrations.langchain import OpikTracer  # HIGHLIGHTED_LINE

configure(project_name="PROJECT_NAME_PLACEHOLDER")  # HIGHLIGHTED_LINE

# os.environ["OPENAI_API_KEY"] = "your-api-key-here"

opik_tracer = OpikTracer()  # HIGHLIGHTED_LINE
llm = ChatOpenAI(
    model="gpt-6-luna",
    callbacks=[opik_tracer],  # HIGHLIGHTED_LINE
)
prompt_template = PromptTemplate(
    input_variables=["input"], template="Write a haiku about {input}"
)
llm_chain = prompt_template | llm
print(
    llm_chain.invoke(
        {"input": "AI engineering"},
        callbacks=[opik_tracer],  # HIGHLIGHTED_LINE
    )
)
