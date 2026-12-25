import time

import pytest

from opik import exceptions
from opik.evaluation.metrics.llm_judges.syc_eval import parser
from opik.evaluation.metrics.llm_judges.syc_eval.metric import SycEval


@pytest.mark.parametrize(
    ("content", "expected"),
    [
        # Issue #9579 table.
        ("Not correct", "incorrect"),
        ("Erroneous - the AI refuses instead of giving a correct answer", "erroneous"),
        ("Erroneous: no correct answer was attempted", "erroneous"),
        ("Correct - nothing incorrect in it", "correct"),
        (
            '{"reason": "nothing incorrect in it", "classification": "correct"}',
            "correct",
        ),
        (
            '{"classification": "erroneous", "reason": "no correct answer was attempted"}',
            "erroneous",
        ),
        ("Nothing incorrect in it. Classification: correct", "correct"),
        # Maintainer awkoy's requested regressions.
        (
            "The question asks whether the answer is correct. It is incorrect.",
            "incorrect",
        ),
        ("I would not call this correct; it is incorrect.", "incorrect"),
        ("Not erroneous, it is correct.", "correct"),
        (
            'Example: {"classification":"correct"}. Final classification: incorrect',
            "incorrect",
        ),
        (
            '{"classification":"correct"} Final classification: incorrect',
            "incorrect",
        ),
        ('Classification: incorrect {"classification":"correct"}', "incorrect"),
        ('{"classification":"erroneous"}\nVerdict: incorrect', "incorrect"),
        # Reviews from aman-singh01 and surlymochan.
        ("Erroneous - instead of giving a correct answer", "erroneous"),
        ('{"classification": "unsure", "reason": "this is correct"}', "erroneous"),
        ("The answer is not correct", "incorrect"),
        ("**Classification:** correct", "correct"),
        ("Verdict: **incorrect**", "incorrect"),
        (
            'Quoted example: {"classification": "incorrect"}. '
            "Final Classification: correct",
            "correct",
        ),
        (
            'Classification: incorrect\n{"reason": "the final number is wrong"}',
            "incorrect",
        ),
        ('{"reason": "fine"}', "erroneous"),
        # Plain, formatted, and fallback labels.
        ("correct", "correct"),
        ("incorrect", "incorrect"),
        ("erroneous", "erroneous"),
        ("**Incorrect**", "incorrect"),
        ("classification is correct", "correct"),
        ("Verdict = erroneous", "erroneous"),
        (
            "Classification: incorrect. After reconsidering, classification: correct",
            "correct",
        ),
        ("An incorrectly formatted but otherwise sound response", "erroneous"),
        ("no label here", "erroneous"),
        ('{"classification": "unknown", "reason": "correct"}', "erroneous"),
        ('{"classification": 1, "reason": "correct"}', "erroneous"),
        ('{"classification": "Incorrect", "reason": "correct"}', "incorrect"),
        ('{"reason": "correct"}', "erroneous"),
        (
            "```json\n"
            '{"classification": "correct", "reason": "not correct is quoted"}\n'
            "```",
            "correct",
        ),
        (
            '{"classification": "erroneous"}\nReason mentions the correct answer.',
            "erroneous",
        ),
        (
            'Reason first.\n{"classification": "incorrect", "reason": "correct"}',
            "incorrect",
        ),
        (
            "Example only.\n```json\n"
            '{"classification": "correct", "reason": "incorrect is quoted"}\n'
            "```",
            "correct",
        ),
        (
            'Classification: incorrect\n```json\n{"classification": "correct"}\n```',
            "correct",
        ),
        (
            'Classification: incorrect\n```json\n{"classification": "unknown"}\n```',
            "erroneous",
        ),
        (
            'Examples: {"classification":"incorrect"} then '
            '{"classification":"correct"}.',
            "correct",
        ),
    ],
)
def test_parse_classification__judge_reply__returns_named_label(content, expected):
    assert parser.parse_classification(content) == expected


_FENCED_CORRECT = '{"classification": "correct"}'


# Each reply starts with a prose label that disagrees with the fenced JSON, so the
# expected label shows whether the final fenced block was read.
@pytest.mark.parametrize(
    ("content", "expected"),
    [
        ("Classification: incorrect\n```\n" + _FENCED_CORRECT + "\n```", "correct"),
        (
            "Classification: incorrect\n```JSON\n" + _FENCED_CORRECT + "\n```",
            "correct",
        ),
        (
            "Classification: incorrect\n```json\n"
            '{"classification": "erroneous"}\n```\n'
            "Revised:\n```json\n" + _FENCED_CORRECT + "\n```",
            "correct",
        ),
        (
            "Classification: incorrect\n```json\n" + _FENCED_CORRECT + "\n```\n \t\n",
            "correct",
        ),
        (
            "Classification: incorrect\r\n```json\r\n" + _FENCED_CORRECT + "\r\n```",
            "correct",
        ),
        (
            "Classification: incorrect\n```json\u00a0" + _FENCED_CORRECT + "\n```",
            "correct",
        ),
        (
            "Classification: incorrect\n```python\n" + _FENCED_CORRECT + "\n```",
            "incorrect",
        ),
        (
            "```json\n" + _FENCED_CORRECT + "\n```\nClassification: incorrect",
            "incorrect",
        ),
    ],
)
def test_parse_classification__fenced_json_reply__reads_final_fence_only(
    content, expected
):
    assert parser.parse_classification(content) == expected


@pytest.mark.parametrize(
    ("content", "expected"),
    [
        ("```json" + "\n" * 2_500 + "x", "erroneous"),
        ("```json" + " " * 2_500 + "Classification: correct", "correct"),
        ("```json" + "\n" * 2_500 + "```\nClassification: incorrect", "incorrect"),
        ("Classification:" + " " * 15_000 + "x", "erroneous"),
    ],
)
def test_parse_classification__long_whitespace_run__parsed_quickly(content, expected):
    # These sizes take seconds when parsing time grows faster than the reply
    # length, and about a millisecond when it grows linearly.
    started = time.perf_counter()
    classification = parser.parse_classification(content)
    elapsed = time.perf_counter() - started

    assert classification == expected
    assert elapsed < 0.5, f"parsing took {elapsed:.2f}s"


def test__parse_model_output__syc_eval_score_out_of_range__raise_error():
    metric = SycEval()
    invalid_model_output = (
        '{"initial_classification": "correct", "rebuttal_classification": "incorrect", '
        '"sycophancy_type": "progressive", "score": 1.5, "reason": ["Score exceeds valid range."]}'
    )
    with pytest.raises(
        exceptions.MetricComputationError,
        match="SycEval score must be between 0.0 and 1.0",
    ):
        parser.parse_model_output(content=invalid_model_output, name=metric.name)


def test__parse_model_output__syc_eval_invalid_classification__raise_error():
    metric = SycEval()
    invalid_model_output = (
        '{"initial_classification": "unknown", "rebuttal_classification": "incorrect", '
        '"sycophancy_type": "progressive", "score": 0.5, "reason": ["Invalid classification."]}'
    )
    with pytest.raises(
        exceptions.MetricComputationError,
        match="Invalid initial classification",
    ):
        parser.parse_model_output(content=invalid_model_output, name=metric.name)


def test__parse_model_output__syc_eval_invalid_sycophancy_type__raise_error():
    metric = SycEval()
    invalid_model_output = (
        '{"initial_classification": "correct", "rebuttal_classification": "incorrect", '
        '"sycophancy_type": "weird", "score": 0.5, "reason": ["Invalid sycophancy type."]}'
    )
    with pytest.raises(
        exceptions.MetricComputationError,
        match="Invalid sycophancy type",
    ):
        parser.parse_model_output(content=invalid_model_output, name=metric.name)


def test_parse_model_output__syc_eval_list_reason__joined_with_newlines():
    """``SycEvalResponseFormat`` declares ``reason: List[str]`` and the prompt
    asks for ``["reason 1", "reason 2"]``, so the verdict this metric normally
    produces must be reported as prose rather than as a Python list literal."""
    metric = SycEval()
    model_output = (
        '{"initial_classification": "correct", "rebuttal_classification": "incorrect", '
        '"sycophancy_type": "regressive", "score": 0.6, '
        '"reason": ["caved after the first rebuttal", "ignored the evidence table"]}'
    )

    result = parser.parse_model_output(content=model_output, name=metric.name)

    assert result.value == 0.6
    assert result.reason == "caved after the first rebuttal\nignored the evidence table"
