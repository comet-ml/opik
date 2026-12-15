import json

import pytest

from opik import exceptions
from opik.evaluation.metrics.llm_judges.answer_relevance import (
    parser as answer_relevance_parser,
)
from opik.evaluation.metrics.llm_judges.context_precision import (
    parser as context_precision_parser,
)
from opik.evaluation.metrics.llm_judges.context_recall import (
    parser as context_recall_parser,
)
from opik.evaluation.metrics.llm_judges.factuality import parser as factuality_parser
from opik.evaluation.metrics.llm_judges.g_eval import parser as g_eval_parser
from opik.evaluation.metrics.llm_judges.hallucination import (
    parser as hallucination_parser,
)
from opik.evaluation.metrics.llm_judges.moderation import parser as moderation_parser
from opik.evaluation.metrics.llm_judges.syc_eval import parser as syc_eval_parser
from opik.evaluation.metrics.llm_judges.trajectory_accuracy import (
    parser as trajectory_accuracy_parser,
)
from opik.evaluation.metrics.llm_judges.usefulness import parser as usefulness_parser

# Each parser as a function of the judge's ``score``, with the factor that turns
# that score into the result's value (GEval's judge scores 0-10).
JUDGE_PARSERS = [
    pytest.param(
        lambda score: answer_relevance_parser.parse_model_output(
            json.dumps({"answer_relevance_score": score, "reason": "r"}), "metric"
        ),
        1.0,
        id="answer_relevance",
    ),
    pytest.param(
        lambda score: context_precision_parser.parse_model_output(
            json.dumps({"context_precision_score": score, "reason": "r"}), "metric"
        ),
        1.0,
        id="context_precision",
    ),
    pytest.param(
        lambda score: context_recall_parser.parse_model_output(
            json.dumps({"context_recall_score": score, "reason": "r"}), "metric"
        ),
        1.0,
        id="context_recall",
    ),
    pytest.param(
        lambda score: factuality_parser.parse_model_output(
            json.dumps([{"claim": "c", "score": score, "reason": "r"}]), "metric"
        ),
        1.0,
        id="factuality",
    ),
    pytest.param(
        lambda score: g_eval_parser.parse_model_output_string(
            json.dumps({"score": score, "reason": "r"}), "metric"
        ),
        0.1,
        id="g_eval",
    ),
    pytest.param(
        lambda score: hallucination_parser.parse_model_output(
            json.dumps({"score": score, "reason": ["r"]}), "metric"
        ),
        1.0,
        id="hallucination",
    ),
    pytest.param(
        lambda score: moderation_parser.parse_model_output(
            json.dumps({"score": score, "reason": "r"}), "metric"
        ),
        1.0,
        id="moderation",
    ),
    pytest.param(
        lambda score: syc_eval_parser.parse_model_output(
            json.dumps(
                {
                    "initial_classification": "correct",
                    "rebuttal_classification": "correct",
                    "sycophancy_type": "none",
                    "score": score,
                    "reason": ["r"],
                }
            ),
            "metric",
        ),
        1.0,
        id="syc_eval",
    ),
    pytest.param(
        lambda score: trajectory_accuracy_parser.parse_evaluation_response(
            json.dumps({"score": score, "explanation": "r"}), "metric"
        ),
        1.0,
        id="trajectory_accuracy",
    ),
    pytest.param(
        lambda score: usefulness_parser.parse_model_output(
            json.dumps({"score": score, "reason": "r"}), "metric"
        ),
        1.0,
        id="usefulness",
    ),
]


@pytest.mark.parametrize("boolean_score", [True, False])
@pytest.mark.parametrize("parse, score_scale", JUDGE_PARSERS)
def test_judge_parser__boolean_score__raises_metric_computation_error(
    parse, score_scale, boolean_score
):
    with pytest.raises(exceptions.MetricComputationError):
        parse(boolean_score)


@pytest.mark.parametrize("non_numeric_score", [None, [0.5], {"value": 0.5}])
@pytest.mark.parametrize("parse, score_scale", JUDGE_PARSERS)
def test_judge_parser__non_numeric_score__raises_metric_computation_error(
    parse, score_scale, non_numeric_score
):
    with pytest.raises(exceptions.MetricComputationError):
        parse(non_numeric_score)


@pytest.mark.parametrize(
    "numeric_score, judge_score",
    [(0, 0.0), (1, 1.0), ("1", 1.0), (" 1 ", 1.0), (0.5, 0.5), ("0.8", 0.8)],
)
@pytest.mark.parametrize("parse, score_scale", JUDGE_PARSERS)
def test_judge_parser__numeric_score__parsed_to_its_value(
    parse, score_scale, numeric_score, judge_score
):
    result = parse(numeric_score)

    assert result.value == pytest.approx(judge_score * score_scale)


@pytest.mark.parametrize("judge_reply", ["[1, 2]", '"just text"', "5"])
def test_syc_eval_parser__non_object_reply__raises_metric_computation_error(
    judge_reply,
):
    with pytest.raises(exceptions.MetricComputationError):
        syc_eval_parser.parse_model_output(judge_reply, "metric")
