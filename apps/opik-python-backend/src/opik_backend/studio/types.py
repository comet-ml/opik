"""Data types and context objects for Optimization Studio."""

import logging
import re
from dataclasses import dataclass
from typing import Dict, Any, NotRequired, Optional, List, TypedDict, Union

from .exceptions import InvalidConfigError

logger = logging.getLogger(__name__)


class ScoringHealth(TypedDict):
    """Scoring-health counters attached to the optimization completion payload.

    Set by the SDK on ``OptimizationResult.details["scoring_health"]`` and
    forwarded to the Java backend as ``metadata.scoring_health`` so the UI
    can surface an exact count of failed vs total scoring calls.
    """

    failed_count: int
    total_count: int


def extract_scoring_health(result: Any) -> Optional[ScoringHealth]:
    """Pull ``{failed_count, total_count}`` off an SDK ``OptimizationResult``.

    Reads ``result.details["scoring_health"]``. Returns ``None`` when the field
    is absent or malformed (older SDK versions), and never raises — the
    completion path must not fail over a missing or bad count.
    """
    try:
        details = getattr(result, "details", None) or {}
        raw = details.get("scoring_health") if isinstance(details, dict) else None
        if (
            isinstance(raw, dict)
            and isinstance(raw.get("failed_count"), int)
            and isinstance(raw.get("total_count"), int)
        ):
            return ScoringHealth(
                failed_count=raw["failed_count"],
                total_count=raw["total_count"],
            )
    except Exception as exc:  # pragma: no cover - defensive; never break completion
        logger.warning("Failed to extract scoring_health from result: %s", exc)
    return None


# Mirrors the SDK's FinishReason literal (opik_optimizer/core/state.py). Kept
# as a validation allowlist so a malformed details dict can't push arbitrary
# strings into the optimization's metadata.
KNOWN_FINISH_REASONS = frozenset(
    {
        "completed",
        "perfect_score",
        "max_trials",
        "no_improvement",
        "error",
        "cancelled",
    }
)


def extract_finish_reason(result: Any) -> Optional[str]:
    """Pull ``finish_reason`` off an SDK ``OptimizationResult``.

    Reads ``result.details["finish_reason"]`` — the SDK's authoritative record
    of why the run ended (perfect score, no improvement, budget exhausted, …).
    Forwarded to the Java backend as ``metadata.finish_reason`` so the UI can
    render the real stop cause instead of a heuristic (OPIK-7511/OPIK-7458).
    Returns ``None`` when absent or not a known reason (older SDKs), and never
    raises — the completion path must not fail over a missing reason.
    """
    try:
        details = getattr(result, "details", None) or {}
        raw = details.get("finish_reason") if isinstance(details, dict) else None
        if isinstance(raw, str):
            if raw in KNOWN_FINISH_REASONS:
                return raw
            # Loud, not silent: an SDK that starts emitting a new reason should
            # surface in logs, not quietly lose the feature until someone digs.
            logger.warning(
                "Dropping unknown finish_reason %r (not in the allowlist); "
                "update KNOWN_FINISH_REASONS if the SDK added a new reason.",
                raw,
            )
    except Exception as exc:  # pragma: no cover - defensive; never break completion
        logger.warning("Failed to extract finish_reason from result: %s", exc)
    return None


def extract_completion_metadata(result: Any) -> Dict[str, Any]:
    """Collect the completion metadata payload off an SDK ``OptimizationResult``.

    Combines ``extract_scoring_health`` and ``extract_finish_reason`` into the
    dict forwarded to the Java backend on ``mark_completed`` (and merged into
    the runner's output). Returns ``{}`` when neither field is available
    (older SDKs), and never raises.
    """
    metadata: Dict[str, Any] = {}
    scoring_health = extract_scoring_health(result)
    if scoring_health is not None:
        metadata["scoring_health"] = scoring_health
    finish_reason = extract_finish_reason(result)
    if finish_reason is not None:
        metadata["finish_reason"] = finish_reason
    return metadata


class OptimizationRunResult(TypedDict):
    """Successful result emitted by ``optimizer_runner`` and returned by
    ``process_optimizer_job``."""

    success: bool
    optimization_id: str
    score: float
    initial_score: Optional[float]
    # The optimized prompt's messages (or a string fallback when the optimizer
    # returns a non-structured prompt); absent if the optimizer produced none.
    optimized_prompt: NotRequired[Union[List[Dict[str, str]], str]]
    # Scoring-health counters from the SDK result; absent when the SDK did not
    # attach them (older SDK versions).
    scoring_health: NotRequired[ScoringHealth]
    # Why the run ended (SDK FinishReason); absent when the SDK did not attach
    # it (older SDK versions).
    finish_reason: NotRequired[str]


class OptimizationErrorResult(TypedDict):
    """Failure result emitted by ``optimizer_runner``. ``process_optimizer_job``
    raises on it rather than returning it."""

    success: bool
    error: str
    traceback: str
    # High-level, user-facing message classified at the source (the subprocess has
    # the real exception type). Surfaced in the UI; ``error``/``traceback`` are the
    # low-level detail kept for the logs. NotRequired for back-compat with older payloads.
    user_message: NotRequired[str]


class OptimizationCancelledResult(TypedDict):
    """Returned by ``process_optimizer_job`` when the run was cancelled."""

    status: str
    optimization_id: str


# What ``process_optimizer_job`` hands back to its caller.
OptimizationJobResult = Union[OptimizationRunResult, OptimizationCancelledResult]


def _convert_template_syntax(text: str) -> str:
    """Convert double curly braces to single curly braces for template variables.

    The frontend uses Mustache-style {{variable}} syntax, but the optimizer
    expects Python-style {variable} syntax.

    Args:
        text: String that may contain {{variable}} patterns

    Returns:
        String with {{variable}} or {{ name }} converted to {variable} or {name}
    """
    # Convert {{variable}} to {variable}, handling spaces, dots, and hyphens
    return re.sub(r"\{\{\s*([^}]+?)\s*\}\}", r"{\1}", text)


@dataclass
class OptimizationJobContext:
    """Context for an optimization job.

    Contains the core identifiers and configuration needed to process
    an optimization job from the Java backend.
    """

    optimization_id: str
    workspace_id: str
    workspace_name: str
    config: Dict[str, Any]
    opik_api_key: Optional[str] = None
    project_name: Optional[str] = None

    @classmethod
    def from_job_message(
        cls, job_message: Dict[str, Any], opik_api_key: Optional[str] = None
    ) -> "OptimizationJobContext":
        """Create context from job message.

        Args:
            job_message: Raw job message from RQ
            opik_api_key: The job's decrypted Opik API key, if any (see ``job_credentials``)

        Returns:
            OptimizationJobContext instance

        Raises:
            KeyError: If required fields are missing
        """
        return cls(
            optimization_id=job_message["optimization_id"],
            workspace_id=job_message["workspace_id"],
            workspace_name=job_message["workspace_name"],
            config=job_message["config"],
            opik_api_key=opik_api_key,
            project_name=job_message.get("project_name"),
        )


@dataclass
class OptimizationConfig:
    """Parsed optimization configuration.

    Extracts and structures the nested configuration from the job message
    for easier access.
    """

    # Dataset
    dataset_name: str

    # Prompt
    prompt_messages: List[Dict[str, str]]

    # Model
    model: str
    model_params: Dict[str, Any]

    # Metric
    metric_type: str
    metric_params: Dict[str, Any]

    # Optimizer
    optimizer_type: str
    optimizer_params: Dict[str, Any]

    # Optional separate model for the optimizer/algorithm itself (GEPA's
    # reflection LM, hierarchical's reasoning model). Defaults to the prompt
    # model when not set.
    optimizer_model: Optional[str] = None
    optimizer_model_params: Optional[Dict[str, Any]] = None

    @classmethod
    def from_dict(cls, config: Dict[str, Any]) -> "OptimizationConfig":
        """Parse config dict into typed object.

        Args:
            config: Configuration dictionary from job message

        Returns:
            OptimizationConfig instance

        Raises:
            InvalidConfigError: If required fields are missing or values are invalid
        """
        try:
            # Extract metric config (use first metric for now)
            metric_config_list = config["evaluation"]["metrics"]
            if not metric_config_list:
                raise ValueError("At least one metric must be defined")

            metric_config = metric_config_list[0]

            # Convert prompt messages template syntax from {{var}} (FE-style) to {var} (optimizer-style)
            prompt_messages = []
            for msg in config["prompt"]["messages"]:
                converted_msg = {
                    "role": msg["role"],
                    "content": _convert_template_syntax(msg["content"])
                    if isinstance(msg["content"], str)
                    else msg["content"],
                }
                prompt_messages.append(converted_msg)

            # The optimizer's own model (optional) is carried inside the optimizer
            # parameters. Pull it out so the remaining params can be passed as
            # kwargs to the optimizer constructor without colliding with `model`.
            optimizer_params = dict(config["optimizer"].get("parameters", {}))
            optimizer_model = optimizer_params.pop("model", None)
            optimizer_model_params = optimizer_params.pop("model_parameters", None)

            return cls(
                dataset_name=config["dataset_name"],
                prompt_messages=prompt_messages,
                model=config["llm_model"]["model"],
                model_params=config["llm_model"].get("parameters", {}),
                metric_type=metric_config["type"],
                metric_params=metric_config.get("parameters", {}),
                optimizer_type=config["optimizer"]["type"],
                optimizer_params=optimizer_params,
                optimizer_model=optimizer_model,
                optimizer_model_params=optimizer_model_params,
            )
        except InvalidConfigError:
            raise
        except KeyError as exc:
            field = str(exc).strip("'\"")
            raise InvalidConfigError(
                field, f"Required configuration field '{field}' is missing"
            ) from exc
        except ValueError as exc:
            raise InvalidConfigError("metrics", str(exc)) from exc


@dataclass
class OptimizationResult:
    """Result of an optimization run."""

    optimization_id: str
    final_score: float
    initial_score: Optional[float]
    metric_name: str
    timestamp: str

    def to_dict(self) -> Dict[str, Any]:
        """Convert result to dictionary for API response.

        Returns:
            Dictionary representation of the result
        """
        return {
            "status": "success",
            "optimization_id": self.optimization_id,
            "final_score": self.final_score,
            "initial_score": self.initial_score,
            "metric_name": self.metric_name,
            "timestamp": self.timestamp,
        }
