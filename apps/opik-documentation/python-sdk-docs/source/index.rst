Opik
====

=============
Main features
=============

The Comet Opik platform is a suite of tools that allow you to evaluate the output of an LLM powered application.

It includes the following features:

- `Tracing <https://www.comet.com/docs/opik/tracing/advanced/log_traces>`_: Ability to log LLM calls and traces to the Opik platform.
- `LLM evaluation metrics <https://www.comet.com/docs/opik/evaluation/metrics/heuristic_metrics>`_: A set of functions that evaluate the output of an LLM, these are both heuristic metrics and LLM as a Judge.
- `Evaluation <https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm>`_: Ability to log test datasets in Opik and evaluate using some of our LLM evaluation metrics.

For a more detailed overview of the platform, you can refer to the `Comet Opik documentation <https://www.comet.com/docs/opik>`_.

============
Installation
============

To get started with the package, you can install it using pip::

   pip install opik

Tracing needs nothing more. The LLM-as-a-judge metrics, :func:`evaluate_prompt`, test suites with
assertions and the simulated user call an LLM through LiteLLM, which ships as the optional
``evaluation`` extra::

   pip install "opik[evaluation]"

To finish configuring the Opik Python SDK, we recommend running the `opik configure` command from the command line:

.. code-block:: bash

   opik configure

You can also call the configure function from the Python SDK:

.. code-block:: python

   import opik

   opik.configure(use_local=False)

=============
Using the SDK
=============

-----------------
Logging LLM calls
-----------------

To log your first trace, you can use the `track` decorator::

   from opik import track

   @track
   def llm_function(input: str) -> str:
      # Your LLM call
      # ...

      return "Hello, world!"

   llm_function("Hello")

**Note:** The `track` decorator supports nested functions, if you track multiple functions, each function call will be associated with the parent trace.

**Integrations**: If you are using LangChain or OpenAI, Comet Opik has `built-in integrations <https://www.comet.com/docs/opik/integrations/langchain>`_ for these libraries.

----------------------------
Using LLM evaluation metrics
----------------------------

The opik package includes a number of LLM evaluation metrics, these are both heuristic metrics and LLM as a Judge.

All available metrics are listed in the `metrics section <evaluation/metrics/index.html>`_.

These evaluation metrics can be used as::

   from opik.evaluation.metrics import Hallucination

   metric = Hallucination()

   input = "What is the capital of France?"
   output = "The capital of France is Paris, a city known for its iconic Eiffel Tower."
   context = "Paris is the capital and most populous city of France."

   score = metric.score(input, output, context)
   print(f"Hallucination score: {score}")

-------------------
Running evaluations
-------------------

Evaluations are run using the `evaluate` function, this function takes a dataset, a task and a list of metrics and returns a dictionary of scores::

   import openai

   from opik import Opik, track
   from opik.evaluation import evaluate
   from opik.evaluation.metrics import Equals, Hallucination
   from opik.integrations.openai import track_openai
   from typing import Dict

   # Define the task to evaluate
   openai_client = track_openai(openai.OpenAI())

   @track()
   def your_llm_application(input: str) -> str:
      response = openai_client.chat.completions.create(
         model="gpt-5.6-terra",
         messages=[{"role": "user", "content": input}],
      )

      return response.choices[0].message.content

   @track()
   def your_context_retriever(input: str) -> str:
      return ["..."]

   # Fetch the dataset
   client = Opik()
   dataset = client.get_dataset(name="your-dataset-name")

   # Define the metrics
   equals_metric = Equals()
   hallucination_metric = Hallucination()

   # Define and run the evaluation
   def evaluation_task(x: Dict):
      return {
         "input": x.input['user_question'],
         "output": your_llm_application(x.input['user_question']),
         "context": your_context_retriever(x.input['user_question'])
      }

   evaluation = evaluate(
      dataset=dataset,
      task=evaluation_task,
      metrics=[equals_metric, hallucination_metric],
   )

---------------
Storing prompts
---------------

You can store prompts in the Opik library using the `Prompt` and `ChatPrompt` objects:

**Text Prompts:**

.. code-block:: python
   
   import opik

   prompt = opik.Prompt(name="my-prompt", prompt="Write a summary of the following text: {{text}}")

**Chat Prompts:**

.. code-block:: python
   
   import opik

   messages = [
       {"role": "system", "content": "You are a helpful assistant."},
       {"role": "user", "content": "Hello, {{name}}!"}
   ]
   chat_prompt = opik.ChatPrompt(name="my-chat-prompt", messages=messages)

=========
Reference
=========

You can learn more about the `opik` python SDK in the following sections:

.. toctree::
   :maxdepth: 1
   
   Opik
   track
   configure
   opik_context/index
   context_manager/index

.. toctree::
   :caption: Integrations
   :maxdepth: 1
   
   integrations/anthropic/index
   integrations/bedrock/index
   integrations/crewai/index
   integrations/dspy/index
   integrations/guardrails/index
   integrations/haystack/index
   integrations/langchain/index
   integrations/llama_index/index
   integrations/openai/index
   integrations/adk/index

.. toctree::
   :caption: Evaluation
   :maxdepth: 1
   
   evaluation/Dataset
   evaluation/TestSuite
   evaluation/run_multi_turn_tests
   evaluation/evaluate
   evaluation/evaluate_prompt
   evaluation/evaluate_experiment
   evaluation/evaluate_threads
   evaluation/scorers
   evaluation/metrics/index
   message_processing_emulation/index

.. toctree::
   :caption: Prompt management
   :maxdepth: 1
   
   library/Prompt
   library/ChatPrompt

.. toctree::
   :caption: Guardrails
   :maxdepth: 1
   
   guardrails/guardrail
   guardrails/topic
   guardrails/pii
   guardrails/prompt_injection
   guardrails/llm_judge
   guardrails/validation_response

.. toctree::
   :caption: Testing
   :maxdepth: 1
   
   testing/llm_unit

.. toctree::
   :caption: Simulation
   :maxdepth: 1
   
   simulation/index

.. toctree::
   :caption: REST API Reference
   :maxdepth: 1
   
   rest_api/overview
   rest_api/clients/index
   rest_api/objects

.. toctree::
   :caption: Objects
   :maxdepth: 1

   Objects/Trace.rst
   Objects/TraceData.rst
   Objects/TracePublic.rst
   Objects/Span.rst
   Objects/SpanData.rst
   Objects/SpanPublic.rst
   Objects/Attachment.rst
   Objects/AttachmentClient.rst
   Objects/FeedbackScoreDict.rst
   Objects/Experiment.rst
   Objects/ExperimentItemContent.rst
   Objects/ExperimentItemReferences.rst
   Objects/EvaluationResult.rst
   Objects/TestResult.rst
   Objects/TestSuiteResult.rst
   Objects/Prompt.rst
   Objects/ChatPrompt.rst
   Objects/ScoreResult.rst
   Objects/OpikBaseModel.rst
   Objects/LiteLLMChatModel.rst
   Objects/DistributedTraceHeadersDict.rst

.. toctree::
   :maxdepth: 1
   :caption: Command Line Interface

   cli

.. toctree::
   :caption: Documentation Guides
   :maxdepth: 1
   
   Opik Documentation <https://www.comet.com/docs/opik/>
