from . import _python_compat
from . import _logging, analytics, environment, error_tracking, package_version
from .api_objects.annotation_queue import (
    TracesAnnotationQueue,
    ThreadsAnnotationQueue,
)
from .api_objects.attachment import Attachment
from .rest_api.types.environment_public import EnvironmentPublic as Environment
from .api_objects import dashboard
from .api_objects.dashboard import Dashboard
from .api_objects.dataset import Dataset
from .api_objects.dataset.test_suite import TestSuite
from .api_objects.dataset.test_suite.types import TestSuiteResult
from .api_objects.experiment.bulk_item import (
    ExperimentItemBulkRecord,
    ExperimentItemBulkSpan,
    ExperimentItemBulkTrace,
)
from .api_objects.experiment.experiment_item import (
    ExperimentItemContent,
    ExperimentItemReferences,
)
from .api_objects.agent_config import Config
from .api_objects.agent_config.context import agent_config_context
from .exceptions import ConfigNotFound, ConfigMismatch, DashboardValidationError
from .api_objects.opik_client import Opik, get_global_client, set_global_client
from .api_objects.prompt import Prompt, ChatPrompt
from .api_objects.prompt.types import PromptType
from .api_objects.span import Span
from .api_objects.trace import Trace
from .configurator.configure import configure
from .decorator.tracker import flush_tracker, track
from .message_processing.data_loss import (
    ErrorsReport,
    FailedMessageInfo,
    FailureReason,
    FlushResult,
)
from .evaluation import (
    ErrorTolerance,
    evaluate,
    evaluate_experiment,
    evaluate_on_dict_items,
    evaluate_prompt,
    evaluate_resume,
    run_multi_turn_tests,
    run_tests,
)
from .integrations.sagemaker import auth as sagemaker_auth
from .plugins.pytest.decorator import llm_unit
from .types import LLMProvider
from . import opik_context
from .tracing_runtime_config import (
    is_tracing_active,
    reset_tracing_to_config_default,
    set_tracing_active,
)
from .decorator.context_manager.span_context_manager import start_as_current_span
from .decorator.context_manager.trace_context_manager import start_as_current_trace
from .simulation import SimulatedUser, run_simulation
from .api_objects.local_recording import record_traces_locally
from .context_storage import project_context
from .opik_context import update_current_trace, update_current_span


_python_compat.install_removed_regex_modules()
_logging.setup()

__version__ = package_version.VERSION
__all__ = [
    "__version__",
    "analytics",
    "TracesAnnotationQueue",
    "ThreadsAnnotationQueue",
    "Attachment",
    "Environment",
    "ErrorTolerance",
    "evaluate",
    "evaluate_prompt",
    "evaluate_experiment",
    "evaluate_on_dict_items",
    "evaluate_resume",
    "run_multi_turn_tests",
    "run_tests",
    "ExperimentItemBulkRecord",
    "ExperimentItemBulkSpan",
    "ExperimentItemBulkTrace",
    "ExperimentItemContent",
    "ExperimentItemReferences",
    "track",
    "flush_tracker",
    "FlushResult",
    "FailedMessageInfo",
    "FailureReason",
    "ErrorsReport",
    "Opik",
    "get_global_client",
    "set_global_client",
    "opik_context",
    "Trace",
    "Span",
    "dashboard",
    "Dashboard",
    "Dataset",
    "TestSuite",
    "TestSuiteResult",
    "llm_unit",
    "configure",
    "Prompt",
    "ChatPrompt",
    "PromptType",
    "LLMProvider",
    "reset_tracing_to_config_default",
    "set_tracing_active",
    "is_tracing_active",
    "start_as_current_span",
    "start_as_current_trace",
    "SimulatedUser",
    "run_simulation",
    "record_traces_locally",
    "Config",
    "ConfigNotFound",
    "ConfigMismatch",
    "DashboardValidationError",
    "agent_config_context",
    "update_current_trace",
    "update_current_span",
    "project_context",
]

sagemaker_auth.setup_aws_sagemaker_session_hook()


if (
    error_tracking.enabled_in_config()
    and not environment.in_pytest()
    and error_tracking.randomized_should_enable_reporting()
):
    error_tracking.setup_sentry_error_tracker()
