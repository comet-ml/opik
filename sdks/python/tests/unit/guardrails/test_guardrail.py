import httpx
import pytest

import opik
import opik.exceptions as exceptions
from opik.guardrails import (
    CustomClassifier,
    Guardrail,
    PII,
    Topic,
    rest_api_client,
    schemas,
)
from opik.guardrails.rules import rule as rule_module
from opik.message_processing.messages import GuardrailBatchMessage
from opik.rest_api import core as rest_api_core


class _FailingLocalRule(rule_module.Rule):
    location = rule_module.RuleLocation.LOCAL

    def validate_local(self, text, client):
        raise exceptions.GuardrailValidationError(
            "LLM judge 'policy' could not be evaluated, failing closed: provider down"
        )


class _PassingLocalRule(rule_module.Rule):
    location = rule_module.RuleLocation.LOCAL

    def validate_local(self, text, client):
        return [
            schemas.ValidationResult(
                validation_passed=True,
                type=schemas.ValidationType.LLM_JUDGE,
                validation_config={"name": "policy"},
                validation_details={"name": "policy", "passed": True},
            )
        ]


def _guardrail_span_output(fake_backend):
    output = fake_backend.trace_trees[0].spans[0].output
    if hasattr(output, "model_dump"):
        output = output.model_dump()
    return output


def _record_opik_calls(monkeypatch, response):
    calls = []

    def validate_on_opik(client, text, validations, timeout_seconds):
        calls.append({"text": text, "validations": validations})
        if isinstance(response, Exception):
            raise response
        return response

    monkeypatch.setattr(rest_api_client, "validate_on_opik", validate_on_opik)

    return calls


def _pii_result(passed):
    return schemas.ValidationResponse(
        validation_passed=passed,
        validations=[
            schemas.ValidationResult(
                validation_passed=passed,
                type=schemas.ValidationType.PII,
                validation_config={"entities": ["EMAIL_ADDRESS"]},
                validation_details={},
            )
        ],
    )


def test_guardrail_validate__local_rule_fails_closed__span_records_output(
    fake_backend,
):
    guardrail = Guardrail(rules=[_FailingLocalRule()])

    with pytest.raises(exceptions.GuardrailValidationError):
        guardrail.validate("some text")

    opik.flush_tracker()

    output = _guardrail_span_output(fake_backend)
    assert output["guardrail_result"] == "failed"
    assert output["validation_passed"] is False
    assert "failing closed" in output["error"]


def test_guardrail_validate__backend_unreachable__span_records_output(
    fake_backend, monkeypatch
):
    _record_opik_calls(monkeypatch, httpx.ConnectError("connection refused"))
    guardrail = Guardrail(rules=[PII(entities=["EMAIL_ADDRESS"])])

    with pytest.raises(exceptions.GuardrailValidationError):
        guardrail.validate("some text")

    opik.flush_tracker()

    output = _guardrail_span_output(fake_backend)
    assert output["guardrail_result"] == "failed"
    assert "failing closed" in output["error"]


def test_guardrail_validate__guardrails_not_available__backend_message_surfaced(
    fake_backend, monkeypatch
):
    _record_opik_calls(
        monkeypatch,
        rest_api_core.ApiError(
            status_code=403,
            body={"message": "Guardrails is available on the Enterprise plan"},
        ),
    )
    guardrail = Guardrail(rules=[PII(entities=["EMAIL_ADDRESS"])])

    with pytest.raises(
        exceptions.GuardrailValidationError,
        match="Guardrails is available on the Enterprise plan",
    ):
        guardrail.validate("some text")


@pytest.mark.parametrize(
    "status_code, body, reason",
    [
        (
            422,
            {"errors": ["text must be at most 16384 characters"]},
            "text must be at most 16384 characters",
        ),
        (502, "<html>502 Bad Gateway</html>", "status code 502"),
    ],
)
def test_guardrail_validate__backend_error_response__error_names_reason_without_headers(
    fake_backend, monkeypatch, status_code, body, reason
):
    _record_opik_calls(
        monkeypatch,
        rest_api_core.ApiError(
            status_code=status_code,
            headers={"set-cookie": "AWSALB=load-balancer-cookie"},
            body=body,
        ),
    )
    guardrail = Guardrail(rules=[PII(entities=["EMAIL_ADDRESS"])])
    expected_error = f"Guardrail could not be evaluated, failing closed: {reason}"

    with pytest.raises(exceptions.GuardrailValidationError) as error:
        guardrail.validate("some text")

    opik.flush_tracker()

    assert str(error.value) == expected_error
    assert _guardrail_span_output(fake_backend)["error"] == expected_error


def test_guardrail_validate__opik_rules__sent_to_opik_in_one_call(
    fake_backend, monkeypatch
):
    calls = _record_opik_calls(monkeypatch, _pii_result(passed=True))
    guardrail = Guardrail(
        rules=[PII(entities=["EMAIL_ADDRESS"]), Topic(restricted_topics=["finance"])]
    )

    result = guardrail.validate("some text")

    assert result.validation_passed is True
    assert calls == [
        {
            "text": "some text",
            "validations": [
                {
                    "type": schemas.ValidationType.PII,
                    "config": {"entities": ["EMAIL_ADDRESS"]},
                },
                {
                    "type": schemas.ValidationType.TOPIC,
                    "config": {"restricted_topics": ["finance"]},
                },
            ],
        }
    ]


def test_guardrail_validate__opik_check_fails__raises_validation_failed(
    fake_backend, monkeypatch
):
    _record_opik_calls(monkeypatch, _pii_result(passed=False))
    guardrail = Guardrail(rules=[PII(entities=["EMAIL_ADDRESS"])])

    with pytest.raises(exceptions.GuardrailValidationFailed) as error:
        guardrail.validate("mail me at someone@example.com")

    assert [validation.type for validation in error.value.failed_validations] == [
        schemas.ValidationType.PII
    ]


def test_guardrail_validate__local_rules_only__opik_not_called(
    fake_backend, monkeypatch
):
    calls = _record_opik_calls(monkeypatch, _pii_result(passed=True))
    guardrail = Guardrail(rules=[_PassingLocalRule()])

    guardrail.validate("some text")

    assert calls == []


def test_guardrail_validate__passing_rule__span_records_passed_output(fake_backend):
    guardrail = Guardrail(rules=[_PassingLocalRule()])

    result = guardrail.validate("some text")

    assert result.guardrail_result == "passed"
    assert result.error is None

    opik.flush_tracker()

    output = _guardrail_span_output(fake_backend)
    assert output["guardrail_result"] == "passed"
    assert output["error"] is None


def _recorded_guardrail_batches(guardrail, monkeypatch):
    """Collect the guardrail batches this guardrail hands to the streamer."""
    batches = []
    original_put = guardrail._client._streamer.put

    def put(message):
        if isinstance(message, GuardrailBatchMessage):
            batches.append(message)
        return original_put(message)

    monkeypatch.setattr(guardrail._client._streamer, "put", put)

    return batches


def test_guardrail_validate__tracing_disabled__validates_without_sending_batch(
    fake_backend, monkeypatch
):
    guardrail = Guardrail(rules=[_PassingLocalRule()])
    batches = _recorded_guardrail_batches(guardrail, monkeypatch)

    opik.set_tracing_active(False)
    try:
        result = guardrail.validate("some text")
    finally:
        opik.reset_tracing_to_config_default()

    assert result.validation_passed is True
    assert len(result.validations) == 1
    assert batches == []


def test_guardrail_validate__distributed_trace__batch_uses_span_trace_and_project(
    fake_backend, monkeypatch
):
    guardrail = Guardrail(rules=[_PassingLocalRule()])
    batches = _recorded_guardrail_batches(guardrail, monkeypatch)

    @opik.track(project_name="remote-project")
    def validate():
        return guardrail.validate("some text")

    result = validate(
        opik_distributed_trace_headers={
            "opik_trace_id": "remote-trace",
            "opik_parent_span_id": "remote-parent",
        }
    )

    assert result.validation_passed is True
    assert len(batches) == 1
    item = batches[0].batch[0]
    assert item.entity_id == "remote-trace"
    assert item.project_name == "remote-project"


def test_guardrail_validate__no_rules__no_guardrail_batch_sent(
    fake_backend, monkeypatch
):
    # The backend rejects an empty guardrail batch, so sending one would report data loss
    # for a guardrail that simply had nothing to check.
    guardrail = Guardrail(rules=[])
    batches = _recorded_guardrail_batches(guardrail, monkeypatch)

    result = guardrail.validate("some text")

    assert result.validation_passed is True
    assert result.validations == []
    assert batches == []


def test_guardrail_validate__rule_produced_results__guardrail_batch_sent(
    fake_backend, monkeypatch
):
    guardrail = Guardrail(rules=[_PassingLocalRule()])
    batches = _recorded_guardrail_batches(guardrail, monkeypatch)

    guardrail.validate("some text")

    assert len(batches) == 1
    assert [item.name for item in batches[0].batch] == [
        schemas.ValidationType.LLM_JUDGE
    ]


def test_guardrail_validate__fine_tuned_model_says_yes__validation_failed_raised(
    fake_backend, monkeypatch
):
    calls = _record_opik_calls(
        monkeypatch,
        schemas.ValidationResponse(
            validation_passed=False,
            validations=[
                schemas.ValidationResult(
                    validation_passed=False,
                    type=schemas.ValidationType.CUSTOM_CLASSIFIER,
                    validation_config={"model_id": "model-1"},
                    validation_details={"score": 0.99},
                )
            ],
        ),
    )
    guardrail = Guardrail(rules=[CustomClassifier(model_id="model-1")])

    with pytest.raises(exceptions.GuardrailValidationFailed) as exception_info:
        guardrail.validate("I'll refund the full amount to your card today.")

    assert calls[0]["validations"] == [
        {
            "type": schemas.ValidationType.CUSTOM_CLASSIFIER,
            "config": {"model_id": "model-1"},
        }
    ]
    assert [failed.type for failed in exception_info.value.failed_validations] == [
        schemas.ValidationType.CUSTOM_CLASSIFIER
    ]
