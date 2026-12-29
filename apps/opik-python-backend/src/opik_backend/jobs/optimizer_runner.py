#!/usr/bin/env python
"""
Optimizer runner script for Optimization Studio.

This script runs in an isolated subprocess and performs the actual optimization.
It reads job data from stdin, runs the optimization, and outputs results to stdout.

All stdout/stderr from this script is captured by the parent process and
streamed to Redis for S3 sync.
"""

import functools
import heapq
import json
import logging
import os
import sys
import threading
import traceback
import warnings

# The backend runs this file as a script, so its source root isn't on sys.path by itself and opik_backend would
# only import if something else happened to add it. Appended, so an installed opik_backend still comes first.
_SOURCE_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
if _SOURCE_ROOT not in sys.path:
    sys.path.append(_SOURCE_ROOT)

# =============================================================================
# IMPORTANT: Deferred imports pattern
# =============================================================================
# Most imports in this file are intentionally placed AFTER environment setup,
# not at the top of the file. This is because:
#
# 1. Rich library reads COLUMNS/LINES env vars at import time to determine
#    terminal dimensions. We must set these BEFORE importing Rich.
#
# 2. opik_optimizer imports Rich internally, so we must configure the
#    environment before importing opik_optimizer.
#
# 3. The Rich console must be reconfigured to write to stderr (for log capture)
#    before opik_optimizer creates its internal console instances.
#
# Import order:
#   1. Standard library (json, logging, os, sys) - safe at top
#   2. Set environment variables (COLUMNS, LINES, FORCE_COLOR, TERM)
#   3. reconfigure_rich_console() - patches Rich's default console
#   4. opik_optimizer and opik_backend modules - now safe to import
# =============================================================================

# Terminal width for Rich output formatting (configurable via env var)
# Default to 150 to accommodate Rich panels with nesting prefixes and emojis
TERMINAL_WIDTH = int(os.environ.get("OPTSTUDIO_LOG_TERM_WIDTH", "150"))

# Set terminal size for Rich output formatting BEFORE importing Rich
os.environ["COLUMNS"] = str(TERMINAL_WIDTH)
os.environ["LINES"] = "50"
# Force Rich to think it has a terminal
os.environ["FORCE_COLOR"] = "1"
os.environ["TERM"] = "xterm-256color"

# Configure logging to stderr for subprocess capture
# Log level is configurable via env var for debugging (default: INFO)
LOG_LEVEL = os.environ.get("OPTSTUDIO_LOG_LEVEL", "INFO").upper()
logging.basicConfig(
    level=getattr(logging, LOG_LEVEL, logging.INFO),
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    stream=sys.stderr,
    force=True,
)

# Suppress noisy third-party library logs
logging.getLogger("pyrate_limiter").setLevel(logging.WARNING)
logging.getLogger("httpx").setLevel(logging.WARNING)
logging.getLogger("httpcore").setLevel(logging.WARNING)
logging.getLogger("LiteLLM").setLevel(logging.WARNING)

# Configure opik_optimizer log level separately (default: DEBUG to show optimizer output)
# This can be set via OPIK_OPTIMIZER_LOG_LEVEL env var (automatically inherited by subprocess)
OPTIMIZER_LOG_LEVEL = os.environ.get("OPIK_OPTIMIZER_LOG_LEVEL", "DEBUG").upper()
logging.getLogger("opik_optimizer").setLevel(
    getattr(logging, OPTIMIZER_LOG_LEVEL, logging.DEBUG)
)

# Suppress Pydantic serialization warnings from LiteLLM
# These occur due to LiteLLM's varying response structures across providers
warnings.filterwarnings("ignore", category=UserWarning, module="pydantic")

logger = logging.getLogger(__name__)
logger.debug(f"TERMINAL_WIDTH: {TERMINAL_WIDTH}")

# Opik backend gateway base URL for LLM calls. optimizer.py sets this in the
# subprocess environment before spawning this runner whenever Optimization
# Studio routes completions through the backend gateway, so it is read once at
# import (mirrors OPIK_URL handling in studio/config.py).
OPENAI_API_BASE = os.getenv("OPENAI_API_BASE")
logger.debug(f"OPENAI_API_BASE configured: {bool(OPENAI_API_BASE)}")


def reconfigure_rich_console():
    """Reconfigure Rich console to output to stderr so we can capture it.

    Rich by default writes to stdout, but we need it on stderr so the
    subprocess capture can collect it while keeping stdout clean for JSON result.
    """
    try:
        from rich.console import Console
        import rich

        # Create a new console that writes to stderr
        stderr_console = Console(
            file=sys.stderr,
            force_terminal=True,
            width=TERMINAL_WIDTH,
            color_system="256",
        )

        # Replace the default console used by Rich
        rich.reconfigure(stderr=stderr_console)

        # Also try to patch the opik_optimizer's console if it has one
        try:
            import opik_optimizer

            if hasattr(opik_optimizer, "console"):
                opik_optimizer.console = stderr_console
        except Exception:
            pass

        logger.debug("Configured Rich console to output to stderr")
    except ImportError:
        logger.warning("Rich not available, skipping console reconfiguration")
    except Exception as e:
        logger.warning(f"Failed to reconfigure Rich console: {e}")


# Workspace the gateway wrappers inject into the Comet-Workspace header. Held in
# a mutable container so the (single) set of wrappers always reflects the latest
# workspace without needing to be torn down and rebuilt.
_gateway_workspace = {"name": None}
# The run's model seed, for gateway calls that carry none: opik_optimizer sends the task model's calls with seed=None,
# so a seed in the model parameters would otherwise not reach them (see build_optimizer_and_prompt).
_gateway_seed = {"value": None}

# The only LiteLLM parameters a gateway call keeps; api_base is then set to the gateway. Model parameters come from
# the caller's optimization config and reach LiteLLM as they are, and LiteLLM reads many of them as a destination,
# a handler or a credential (fallbacks, model_list, sagemaker_base_url, ...), so anything not listed is dropped.
_ALLOWED_PARAMS = frozenset({
    # What Studio's call sites (opik_optimizer, LiteLLMAgent, the GEval and JSON schema metrics) pass themselves.
    "model", "messages", "tools", "tool_choice", "parallel_tool_calls", "response_format", "metadata",
    "num_retries", "timeout", "stream", "extra_headers", "n", "seed", "logprobs", "top_logprobs",
    # Generation settings the Studio form saves under the API's own names; custom_parameters carries the
    # provider-specific ones (thinking level, Anthropic effort, OpenRouter sampling) in the gateway's request body.
    "temperature", "top_p", "max_tokens", "max_completion_tokens", "stop", "presence_penalty",
    "frequency_penalty", "reasoning_effort", "custom_parameters",
    # The same OpenRouter sampling settings, as older saved runs carry them, flat.
    "top_k", "min_p", "top_a", "repetition_penalty",
    # LiteLLM's other OpenAI parameters that only shape the output or attribute the call. Left out on purpose: those
    # that pick a service tier, store or cache the call, add retries or server-side tools, or change the output type.
    "user", "safety_identifier", "logit_bias", "verbosity", "prediction", "stream_options", "thinking",
})
# Headers the gateway reads a caller's identity from (opik-backend's AuthFilter: the workspace header, the API key in
# Authorization, the session cookie), plus the proxy's, compared in lower case. A caller's value is dropped, so a
# gateway call always carries the job's own workspace and the credential LiteLLM sets.
_IDENTITY_HEADERS = frozenset({"comet-workspace", "authorization", "proxy-authorization", "cookie"})
# Names already logged as dropped; one job runs in one process, so this logs each name once per job.
_dropped_params_logged = set()
_dropped_headers_logged = set()


_LOGGED_NAMES = 5
_LOGGED_NAME_LENGTH = 64


_dropped_names_lock = threading.Lock()


def _name_sample(names):
    """The count and the first few names, shortened and escaped, so a log line stays one bounded line."""
    sample = [repr(str(name)[:_LOGGED_NAME_LENGTH]) for name in heapq.nsmallest(_LOGGED_NAMES, names, key=str)]
    more = ", ..." if len(names) > _LOGGED_NAMES else ""
    return f"{len(names)} ({', '.join(sample)}{more})"


def _log_dropped_once(message, names, logged):
    """Logs names not logged before; claiming them under the lock keeps concurrent calls from logging them twice."""
    with _dropped_names_lock:
        new = names - logged
        logged.update(new)
    if new:
        # Names only: values can be credentials or URLs.
        logger.warning(f"{message}: {_name_sample(new)}")


def route_litellm_calls_through_gateway(workspace_name):
    """Attach the ``Comet-Workspace`` header to gateway LLM calls.

    Optimization Studio routes every LiteLLM completion through the Opik
    backend gateway (``OPENAI_API_BASE``, set in optimizer.py). The gateway
    authenticates each request per workspace, reading the ``Comet-Workspace``
    header — the same header the SDK and playground send. LiteLLM's
    OpenAI-compatible path only forwards ``Authorization`` by default, so
    without this header the gateway rejects every call with
    403 "Workspace name should be provided", regardless of project name.

    The header is injected via ``extra_headers`` (which LiteLLM merges with the
    auth header) by wrapping ``litellm.completion``/``litellm.acompletion``.
    Both call sites in opik_optimizer resolve these attributes at call time, so
    patching them before the optimization runs is sufficient. Guarded on
    ``OPENAI_API_BASE`` so direct-provider calls are never touched.

    Idempotent: the wrappers are installed at most once. Calling again with a
    different ``workspace_name`` updates the injected value in place rather than
    stacking another wrapper.
    """
    if not workspace_name or not OPENAI_API_BASE:
        return

    import litellm

    # Always reflect the latest workspace; the wrappers read this dynamically.
    _gateway_workspace["name"] = workspace_name

    # Install the wrappers only once — they pick up workspace changes via the
    # shared container above.
    if getattr(litellm.completion, "_opik_gateway_wrapped", False):
        return

    def _add_workspace_header(kwargs):
        # Pinned to the gateway: nothing passed in can pick another host, handler or credential.
        dropped = kwargs.keys() - _ALLOWED_PARAMS
        for name in dropped:
            del kwargs[name]
        _log_dropped_once("Dropped model parameters not passed to the gateway", dropped, _dropped_params_logged)
        kwargs["api_base"] = OPENAI_API_BASE
        if kwargs.get("seed") is None and _gateway_seed["value"] is not None:
            kwargs["seed"] = _gateway_seed["value"]
        extra_headers = {}
        dropped_headers = set()
        for name, value in dict(kwargs.get("extra_headers") or {}).items():
            if str(name).lower() in _IDENTITY_HEADERS:
                dropped_headers.add(str(name))
            else:
                extra_headers[name] = value
        _log_dropped_once("Dropped headers not passed to the gateway", dropped_headers, _dropped_headers_logged)
        extra_headers["Comet-Workspace"] = _gateway_workspace["name"]
        kwargs["extra_headers"] = extra_headers
        return kwargs

    original_completion = litellm.completion
    original_acompletion = litellm.acompletion

    @functools.wraps(original_completion)
    def completion_with_workspace(*args, **kwargs):
        return original_completion(*args, **_add_workspace_header(kwargs))

    @functools.wraps(original_acompletion)
    async def acompletion_with_workspace(*args, **kwargs):
        return await original_acompletion(*args, **_add_workspace_header(kwargs))

    completion_with_workspace._opik_gateway_wrapped = True
    acompletion_with_workspace._opik_gateway_wrapped = True

    litellm.completion = completion_with_workspace
    litellm.acompletion = acompletion_with_workspace
    logger.debug("Routing LiteLLM calls through gateway with Comet-Workspace header")


def _gateway_model(model: str) -> str:
    """Prefix with ``openai/`` so LiteLLM uses its OpenAI handler — the only one
    that honors ``OPENAI_API_BASE`` (the gateway). LiteLLM strips exactly one
    prefix, so the gateway gets the stored id unchanged. Always prefix, even ids
    that already start with ``openai/``: those are OpenRouter ids, and skipping
    the prefix would send ``gpt-5-nano`` to native OpenAI."""
    return f"openai/{model}"


def _with_stream(params):
    """The gateway requires an explicit ``stream`` field; LiteLLM omits it by
    default, which NPEs the Java backend's Anthropic mapper."""
    params = dict(params or {})
    params.setdefault("stream", False)
    return params


def _pop_seed(params):
    """``(params without seed, seed)``. opik_optimizer passes its own ``seed`` argument on every LLM call, next to
    the model parameters, so a seed left among them fails the call with "multiple values for 'seed'"."""
    params = dict(params)
    return params, params.pop("seed", None)


def build_optimizer_and_prompt(config):
    """Build the optimizer and the prompt for a parsed ``OptimizationConfig``.

    The prompt (task evaluation) uses the configured prompt model and its
    parameters; the optimizer/algorithm uses its own configured model and
    parameters (GEPA's reflection LM, hierarchical's reasoning model), defaulting
    to the prompt model when none was picked. Both models are routed through the
    gateway. ``config`` is not modified — the gateway-routed task model is
    carried on the returned ``prompt.model``, which the metric reuses.

    Returns ``(optimizer, prompt)``.
    """
    from opik_optimizer import ChatPrompt
    from opik_backend.studio.optimizers import (
        LLM_MAX_TOKENS,
        OptimizerFactory,
        ensure_default_model_params,
    )

    task_model = _gateway_model(config.model)
    task_params, task_seed = _pop_seed(_with_stream(config.model_params))
    optimizer_seed = None

    if config.optimizer_model:
        optimizer_model = _gateway_model(config.optimizer_model)
        optimizer_model_params, optimizer_seed = _pop_seed(_with_stream(config.optimizer_model_params))
    else:
        # No separate algorithm model — default to the prompt model. Still honor
        # optimizer model_parameters if the config set them without a model
        # (saved configs / API clients), instead of silently dropping them.
        optimizer_model = task_model
        # The prompt's output limit is sized for its answers. The algorithm writes
        # whole prompts and JSON analyses, so it gets at least the factory default,
        # under the prompt's field name: the same model's gateway route reads that
        # name, while some routes ignore the factory's max_tokens.
        optimizer_model_params, optimizer_seed = (
            _pop_seed(_with_stream(config.optimizer_model_params))
            if config.optimizer_model_params is not None
            else ({
                key: (
                    max(value or 0, LLM_MAX_TOKENS)
                    if key in ("max_tokens", "max_completion_tokens")
                    else value
                )
                for key, value in task_params.items()
            }, None)
        )

    # opik_optimizer sends the optimizer's seed on its own LLM calls and seed=None on the task model's, so the run's
    # model seed (the prompt model's first) becomes the optimizer's seed, unless the optimizer parameters set one,
    # and the gateway wrapper fills it into the calls that carry none.
    optimizer_params = dict(config.optimizer_params or {})
    seed = task_seed if task_seed is not None else optimizer_seed
    _gateway_seed["value"] = seed
    if seed is not None:
        optimizer_params.setdefault("seed", seed)
        if optimizer_params["seed"] != seed:
            logger.info("The model parameters' seed is not used: the optimizer's own seed is sent on its LLM calls")

    # The factory injects defaults (e.g. max_tokens) into the optimizer params.
    optimizer = OptimizerFactory.build(
        config.optimizer_type,
        optimizer_model,
        optimizer_model_params,
        optimizer_params,
    )
    # Set the model on the prompt itself — the optimizer uses its own model for
    # reasoning, while baseline/per-trial task calls run through the prompt's
    # model. Apply the same max_tokens default so task calls don't truncate.
    prompt = ChatPrompt(
        messages=config.prompt_messages,
        model=task_model,
        # deterministic: this model's completions are what the metric scores, so
        # pin its temperature where the provider honours it. Best-effort, not a
        # guarantee — models that fix their own temperature (the gpt-5 family)
        # stay sampled, so the stop conditions tolerate score noise themselves.
        model_parameters=ensure_default_model_params(
            task_params, deterministic=True, model=config.model
        ),
    )
    return optimizer, prompt


def main():
    """Main entry point for optimizer runner subprocess."""
    try:
        # Start the isolation template before reading the job or its credentials, so a code metric's
        # isolated worker forks from the template and not from this process once it holds them.
        from opik_backend.executor_process import isolation_enabled, start_job_isolation_template
        if isolation_enabled():
            start_job_isolation_template()

        # Read input from stdin
        input_data = sys.stdin.read()
        if not input_data:
            raise ValueError("No input data received from stdin")

        payload = json.loads(input_data)
        job_message = payload.get("data", {})

        logger.debug(
            f"Optimizer runner started with job: {job_message.get('optimization_id', 'unknown')}"
        )

        # Reconfigure Rich console BEFORE importing opik_optimizer
        reconfigure_rich_console()

        # Import after setting up environment
        from opik_backend.studio import OptimizationJobContext
        from opik_backend.studio.types import (
            OptimizationConfig,
            OptimizationRunResult,
            extract_completion_metadata,
        )
        from opik_backend.studio.helpers import (
            initialize_opik_client,
            load_and_validate_dataset,
            run_optimization,
        )
        from opik_backend.studio.metrics import MetricFactory
        from opik_backend.studio.status_manager import (
            OptimizationStatusManager,
            optimization_lifecycle,
        )

        # Parse job context and config
        # The parent worker passes the decrypted key through the environment, never in the job data.
        context = OptimizationJobContext.from_job_message(
            job_message, opik_api_key=os.environ.get("OPIK_API_KEY") or None
        )
        config = OptimizationConfig.from_dict(job_message.get("config", {}))

        # Ensure every gateway-routed LLM call carries the workspace header so
        # the backend can authenticate it (see optimizer.py for OPENAI_API_BASE).
        route_litellm_calls_through_gateway(context.workspace_name)

        # Ensure optimizer_params is a dict and force verbose for Rich output.
        config.optimizer_params = config.optimizer_params or {}
        config.optimizer_params["verbose"] = True

        logger.debug(f"Processing optimization: {context.optimization_id}")

        # Initialize Opik client (sets env vars for SDK)
        client = initialize_opik_client(context)

        # Create status manager
        status_manager = OptimizationStatusManager(client, str(context.optimization_id))

        # Run optimization with lifecycle management
        with optimization_lifecycle(status_manager):
            # Load dataset
            dataset, dataset_size = load_and_validate_dataset(
                client, config.dataset_name, context.project_name
            )

            # Build the optimizer + prompt: resolves the gateway-routed prompt
            # (task) model and the optimizer (algorithm) model, each with their
            # configured parameters. See build_optimizer_and_prompt.
            optimizer, prompt = build_optimizer_and_prompt(config)

            # Build metric function — reuse the prompt's gateway-routed model so
            # LLM-as-judge metrics route through the gateway too.
            metric_fn = MetricFactory.build(
                config.metric_type,
                config.metric_params,
                prompt.model,
                dataset_items_provider=lambda: list(dataset.get_items()),
                project_name=context.project_name,
            )

            # Run optimization
            result = run_optimization(
                optimizer=optimizer,
                optimization_id=str(context.optimization_id),
                prompt=prompt,
                dataset=dataset,
                metric_fn=metric_fn,
                project_name=context.project_name,
                dataset_size=dataset_size,
            )

            # Build result dict
            output: OptimizationRunResult = {
                "success": True,
                "optimization_id": str(context.optimization_id),
                "score": result.score,
                "initial_score": result.initial_score,
            }

            # Add optimized prompt if available
            if hasattr(result, "prompt") and result.prompt:
                # result.prompt could be a ChatPrompt object or a list of messages
                if hasattr(result.prompt, "messages"):
                    output["optimized_prompt"] = result.prompt.messages
                elif isinstance(result.prompt, list):
                    output["optimized_prompt"] = result.prompt
                else:
                    output["optimized_prompt"] = str(result.prompt)

            # Forward scoring_health and finish_reason from the SDK result to
            # the backend as metadata.scoring_health / metadata.finish_reason
            # so the UI can show an exact failed/total count and the
            # authoritative stop cause (OPIK-7511/OPIK-7458). The extractor
            # returns {} for older SDKs or malformed data and never raises.
            completion_metadata = extract_completion_metadata(result)
            output.update(completion_metadata)
            if completion_metadata:
                status_manager.set_completion_metadata(completion_metadata)
                logger.debug(
                    "Queued completion metadata: %s", sorted(completion_metadata)
                )

        # Output result as JSON on last line of stdout
        print(json.dumps(output))

    except Exception as e:
        logger.exception(f"Optimization failed: {e}")

        # Output error as JSON, including the full traceback so the parent
        # process (and CI) can surface what failed inside this subprocess.
        # Local import: an exception can fire before the deferred import above.
        from opik_backend.studio.types import OptimizationErrorResult

        # Classify HERE, where the real exception object (typed Studio errors and
        # provider SDK exceptions) is available, into a high-level user-facing
        # message. Fall back to a generic message if even the classifier import
        # fails (e.g. a very early environment failure).
        try:
            from opik_backend.studio.errors import to_user_facing_message

            user_message = to_user_facing_message(e)
        except Exception:
            user_message = (
                "The optimization run ran into an unexpected error and stopped. "
                "Open the logs for the full details."
            )

        error_output: OptimizationErrorResult = {
            "success": False,
            "error": str(e),
            "user_message": user_message,
            "traceback": traceback.format_exc(),
        }
        print(json.dumps(error_output))
        sys.exit(1)


if __name__ == "__main__":
    main()
