Guardrail Policies Client
=========================

The Guardrail Policies client manages the workspace's guardrail policies: named groups of rules that an
application runs with :meth:`opik.guardrails.Guardrail.from_stored_policies`.

.. autoclass:: opik.rest_api.guardrail_policies.client.GuardrailPoliciesClient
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

   # Create a policy with a PII rule and a custom classifier
   client.rest_client.guardrail_policies.create_guardrail_policy(
       name="support-replies",
       execution_scope="on_request",
       rules=[
           {"type": "PII", "config": {"entities": ["EMAIL_ADDRESS", "PHONE_NUMBER"]}},
           {
               "type": "CUSTOM_CLASSIFIER",
               "config": {"prompt": "Does the text promise a refund or a discount the company does not offer?"},
           },
       ],
   )

   # List the workspace's policies
   policies = client.rest_client.guardrail_policies.find_guardrail_policies(page=1, size=10)
   for policy in policies.content:
       print(policy.name, [rule.type for rule in policy.rules])

A policy holds at most one rule of each type. Creating, editing and deleting policies needs the
**Configure workspace preferences** permission. See
`Policies <https://www.comet.com/docs/opik/guardrails/policies>`_.
