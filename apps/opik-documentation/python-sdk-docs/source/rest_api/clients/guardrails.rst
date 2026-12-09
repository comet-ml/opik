Guardrails Client
=================

The Guardrails client runs guardrail checks on a text and logs guardrail results. To guard an application,
prefer :class:`opik.guardrails.Guardrail`, which builds on this client and logs each check as a span.

.. autoclass:: opik.rest_api.guardrails.client.GuardrailsClient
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

   # Check a text against a PII rule and a custom classifier
   result = client.rest_client.guardrails.validate_guardrails(
       text="Call me at 555-0123, and I'll refund you in full.",
       validations=[
           {"type": "PII", "config": {"entities": ["PHONE_NUMBER"]}},
           {
               "type": "CUSTOM_CLASSIFIER",
               "config": {"prompt": "Does the text promise a refund or a discount the company does not offer?"},
           },
       ],
   )

   print(result.validation_passed)
   for validation in result.validations:
       print(validation)

A custom classifier's config holds either a ``prompt``, judged by Opik's model, or the ``model_id`` of a fine-tuned
model. See `Custom classifiers <https://www.comet.com/docs/opik/guardrails/custom-classifiers>`_.
