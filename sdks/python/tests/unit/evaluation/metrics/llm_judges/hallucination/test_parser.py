from opik import logging_messages, exceptions
from opik.evaluation.metrics.llm_judges.hallucination import parser
import pytest
from opik.evaluation.metrics.llm_judges.hallucination.metric import Hallucination


def test_hallucination_score_out_of_range():
    metric = Hallucination()
    invalid_model_output = (
        '{"score": 1.2, "reason": "Score exceeds valid range."}'  # Score > 1.0
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match=logging_messages.HALLUCINATION_DETECTION_FAILED,
    ):
        parser.parse_model_output(content=invalid_model_output, name=metric.name)


def test_parse_model_output__hallucination_list_reason__joined_with_newlines():
    """``HallucinationResponseFormat`` declares ``reason: List[str]`` and the
    prompt asks for ``["reason 1", "reason 2"]``, so the normal verdict arrives
    as a list. It must reach the user as the prose the metric docstring shows,
    not as a Python list literal."""
    metric_output = (
        '{"score": 0.8, "reason": ["contradicts the supplied context",'
        ' "invents a population figure"]}'
    )

    result = parser.parse_model_output(content=metric_output, name="m")

    assert (
        result.reason == "contradicts the supplied context\ninvents a population figure"
    )


def test_parse_model_output__hallucination_single_item_list__no_list_syntax():
    result = parser.parse_model_output(
        content='{"score": 0.4, "reason": ["one unsupported claim"]}', name="m"
    )

    assert result.reason == "one unsupported claim"


def test_parse_model_output__hallucination_string_reason__returned_as_text():
    """Models ignore ``response_format`` often enough that the string shape the
    prompt does not ask for stays a supported input."""
    result = parser.parse_model_output(
        content='{"score": 0.4, "reason": "one prose reason"}', name="m"
    )

    assert result.reason == "one prose reason"


def test_parse_model_output__hallucination_empty_reason_list__no_reason_provided():
    result = parser.parse_model_output(content='{"score": 0.4, "reason": []}', name="m")

    assert result.reason == "No reason provided"


def test_parse_model_output__missing_or_null_reason__defaults_gracefully():
    for payload in ('{"score": 0.0}', '{"score": 0.0, "reason": null}'):
        result = parser.parse_model_output(content=payload, name="m")
        assert result.value == 0.0
        assert result.reason == "No reason provided"


def test_parse_model_output__think_block_and_trailing_prose__parses_cleanly():
    content = (
        '<think>Checking {context} vs {output}, draft {"score": 0.9}</think>\n'
        '{"score": 0.2, "reason": ["mostly supported"]}\nNote: done.'
    )
    result = parser.parse_model_output(content=content, name="m")

    assert result.value == pytest.approx(0.2)
    assert result.reason == "mostly supported"


@pytest.mark.parametrize(
    "invalid_output",
    [
        '[{"score": 0.5, "reason": ["ok"]}]',
        '{"score": true, "reason": ["bool score"]}',
        '{"score": NaN, "reason": ["nan score"]}',
        '{"score": -0.1, "reason": ["negative"]}',
        '{"reason": ["missing score"]}',
    ],
)
def test_parse_model_output__invalid_payload_shapes__raises_metric_error(
    invalid_output: str,
):
    with pytest.raises(
        exceptions.MetricComputationError,
        match=logging_messages.HALLUCINATION_DETECTION_FAILED,
    ):
        parser.parse_model_output(content=invalid_output, name="m")
