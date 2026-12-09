Guardrail Models Client
=======================

The Guardrail Models client manages the models a workspace fine-tunes on its own labelled examples for custom
classifier rules: listing them, following their training runs, changing their question, cancelling a run and
deleting a model.

.. note::

   Fine-tuning is rolling out gradually; where it is not enabled for the deployment, these calls answer 403.
   Create and retrain a model in the Opik UI or with a multipart upload to the REST API, as shown in
   `Custom classifiers <https://www.comet.com/docs/opik/guardrails/custom-classifiers#use-the-rest-api>`_.

.. autoclass:: opik.rest_api.guardrail_models.client.GuardrailModelsClient
   :members:
   :undoc-members:
   :show-inheritance:
   :inherited-members:
   :exclude-members: with_raw_response

Usage Example
-------------

.. code-block:: python

   import opik

   client = opik.Opik()
   models = client.rest_client.guardrail_models

   # The models a custom classifier rule can use: those with a completed training run
   page = models.find_guardrail_models(usable_only=True)
   for model in page.content:
       print(model.id, model.name, model.serving_run.status)

   # Follow a model's training runs, newest first
   runs = models.find_guardrail_training_runs(model_id, page=1, size=10)
   for run in runs.content:
       print(run.status, run.attempt, run.status_message)

   # Cancel a run that is queued or training
   models.cancel_guardrail_training_run(model_id, run_id)

   # Change the question the model is asked, with no retraining
   models.update_guardrail_model(
       model_id,
       config={"prompt": "Does the text promise a refund or a discount the company does not offer?"},
   )

To use a model in a policy, give a custom classifier rule its id:
``{"type": "CUSTOM_CLASSIFIER", "config": {"model_id": model_id}}``.
