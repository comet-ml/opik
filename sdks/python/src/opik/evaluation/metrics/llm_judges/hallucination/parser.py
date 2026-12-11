import logging
import opik.exceptions as exceptions
import opik.logging_messages as logging_messages
from opik.evaluation.metrics import score_result
from opik.evaluation.metrics.llm_judges import parsing_helpers

LOGGER = logging.getLogger(__name__)


def parse_model_output(content: str, name: str) -> score_result.ScoreResult:
    try:
        dict_content = parsing_helpers.extract_json_content_or_raise(content)
        if not isinstance(dict_content, dict):
            raise exceptions.MetricComputationError(
                f"Expected JSON object from hallucination judge, got {type(dict_content).__name__}"
            )

        raw_score = dict_content["score"]
        if isinstance(raw_score, bool):
            raise exceptions.MetricComputationError(
                f"Hallucination score must be numeric, got bool ({raw_score})"
            )

        score = float(raw_score)

        if not (0.0 <= score <= 1.0):
            raise exceptions.MetricComputationError(
                f"Hallucination score must be between 0.0 and 1.0, got {score}"
            )

        reason = dict_content.get("reason")
        reason_text = (
            "No reason provided"
            if reason is None
            else parsing_helpers.reason_to_text(reason)
        )

        return score_result.ScoreResult(
            name=name,
            value=score,
            reason=reason_text,
        )
    except Exception as e:
        LOGGER.error(f"Failed to parse model output: {e}", exc_info=True)
        raise exceptions.MetricComputationError(
            logging_messages.HALLUCINATION_DETECTION_FAILED
        )
