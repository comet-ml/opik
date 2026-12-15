import pydantic
import enum
from typing import Dict, Any, List, Optional

from opik.rest_api.types.check_public_result import CheckPublicResult


class ValidationType(str, enum.Enum):
    PII = "PII"
    TOPIC = "TOPIC"
    LLM_JUDGE = "LLM_JUDGE"
    PROMPT_INJECTION = "PROMPT_INJECTION"
    CUSTOM_CLASSIFIER = "CUSTOM_CLASSIFIER"


class ValidationResult(pydantic.BaseModel):
    validation_passed: bool
    type: ValidationType
    validation_config: Dict[str, Any]
    validation_details: Dict[str, Any]
    # Set by a local rule (LLM judge) when its check could not run. The Opik backend
    # never sets it: when its checks cannot run it answers 503 instead of a verdict.
    error: Optional[str] = None


class ValidationResponse(pydantic.BaseModel):
    validation_passed: bool
    validations: List[ValidationResult]
    # These are client side injected
    guardrail_result: Optional[CheckPublicResult] = None
    # Set when the guardrail could not be evaluated (backend unreachable, timeout,
    # guardrails not available, or an LLM judge failure). Kept on the response so the
    # guardrail span still carries an output when failing closed, rather than only an error.
    error: Optional[str] = None
