from __future__ import annotations
import configparser
import locale
import logging
import os
import sys
import pathlib
import typing
import urllib.parse
from typing import Any, Dict, Final, List, Literal, Optional, Tuple, Type, Union

import pydantic
import pydantic_settings
from pydantic.fields import FieldInfo
from pydantic_settings import BaseSettings, InitSettingsSource
from pydantic_settings.sources import ConfigFileSourceMixin

from . import dict_utils, url_helpers
from .api_key import opik_api_key

PathType = Union[
    pathlib.Path,
    str,
    List[Union[pathlib.Path, str]],
    Tuple[Union[pathlib.Path, str], ...],
]

_SESSION_CACHE_DICT: Dict[str, Any] = {}

MAX_BATCH_SIZE_MB = 5

OPIK_URL_CLOUD: Final[str] = "https://www.comet.com/opik/api/"
OPIK_URL_LOCAL: Final[str] = "http://localhost:5173/api/"

OPIK_PROJECT_DEFAULT_NAME: Final[str] = "Default Project"
OPIK_WORKSPACE_DEFAULT_NAME: Final[str] = "default"

CONFIG_FILE_PATH_DEFAULT: Final[str] = "~/.opik.config"

ANALYTICS_URL_DEFAULT: Final[str] = "https://stats.comet.com/notify/event/"

LOGGER = logging.getLogger(__name__)


def _resolve_config_file_path() -> str:
    """Return ``OPIK_CONFIG_PATH``, or the default when it is unset or blank."""
    raw = os.getenv("OPIK_CONFIG_PATH")
    if raw is None or not raw.strip():
        return CONFIG_FILE_PATH_DEFAULT
    return raw.strip()


# Telemetry switches still reject an empty value: their default is "on", so
# falling back to it would start reporting for someone who meant "off".
_SETTINGS_REJECTING_EMPTY_ENV_VALUE: Final = frozenset(
    {"analytics_enable", "sentry_enable"}
)


def _empty_env_value_means_unset(name: str, field: Optional[FieldInfo]) -> bool:
    if field is None or name in _SETTINGS_REJECTING_EMPTY_ENV_VALUE:
        return False
    annotation = field.annotation
    return annotation is not str and str not in typing.get_args(annotation)


class EnvSettingsSourceSkippingEmptyValues(pydantic_settings.EnvSettingsSource):
    """
    Treats an empty or whitespace-only OPIK_* variable as unset for settings
    that cannot hold text (numbers, flags, log levels), so
    ``OPIK_TRACK_DISABLE=`` falls back to the config file or the default
    instead of failing validation. Empty text
    settings keep their meaning: an empty ``OPIK_ANALYTICS_URL`` or
    ``OPIK_SENTRY_DSN`` still turns reporting off.
    """

    def __call__(self) -> Dict[str, Any]:
        fields = self.settings_cls.model_fields
        return {
            name: value
            for name, value in super().__call__().items()
            if not (
                isinstance(value, str)
                and not value.strip()
                and _empty_env_value_means_unset(name, fields.get(name))
            )
        }


class IniConfigSettingsSource(InitSettingsSource, ConfigFileSourceMixin):
    """
    A source class that loads variables from a INI file
    """

    def __init__(
        self,
        settings_cls: Type[BaseSettings],
    ):
        config_file_path = _resolve_config_file_path()
        expanded_path = pathlib.Path(config_file_path).expanduser()
        if config_file_path != CONFIG_FILE_PATH_DEFAULT and not expanded_path.exists():
            LOGGER.warning(
                f"Config file not found at the path '{expanded_path}' provided by the `OPIK_CONFIG_PATH` environment variable."
            )
        self.ini_data = self._read_files(expanded_path)

        super().__init__(settings_cls, self.ini_data)

    def _read_file(self, file_path: pathlib.Path) -> Dict[str, Any]:
        config = configparser.ConfigParser(interpolation=None)
        try:
            # "utf-8-sig" also reads files that start with a BOM (Windows PowerShell 5.1 writes one)
            config.read(file_path, encoding="utf-8-sig")
        except UnicodeDecodeError:
            # Files saved in the system's legacy encoding (e.g. cp1252) used to load, keep them working
            config = configparser.ConfigParser(interpolation=None)
            config.read(file_path, encoding=locale.getpreferredencoding(False))
        config_values = {
            section: dict(config.items(section)) for section in config.sections()
        }

        if "opik" in config_values:
            return config_values["opik"]

        return {}


class OpikConfig(pydantic_settings.BaseSettings):
    """
    Initializes every configuration variable with the first
    found value. The order of sources used:
    1. User passed values
    2. Session config dict (can be populated by calling `update_session_config(...)`)
    3. Environment variables (they must start with "OPIK_" prefix)
    4. Load from file
    5. Default values
    """

    model_config = pydantic_settings.SettingsConfigDict(env_prefix="opik_")

    @classmethod
    def settings_customise_sources(
        cls,
        settings_cls: Type[pydantic_settings.BaseSettings],
        init_settings: pydantic_settings.PydanticBaseSettingsSource,
        env_settings: pydantic_settings.PydanticBaseSettingsSource,
        dotenv_settings: pydantic_settings.PydanticBaseSettingsSource,
        file_secret_settings: pydantic_settings.PydanticBaseSettingsSource,
    ) -> Tuple[pydantic_settings.PydanticBaseSettingsSource, ...]:
        return (
            init_settings,
            pydantic_settings.InitSettingsSource(
                pydantic_settings.BaseSettings, _SESSION_CACHE_DICT
            ),
            EnvSettingsSourceSkippingEmptyValues(settings_cls),
            IniConfigSettingsSource(settings_cls=cls),
        )

    # Below are Opik configurations

    url_override: str = OPIK_URL_CLOUD
    """Opik backend base URL"""

    project_name: str = OPIK_PROJECT_DEFAULT_NAME
    """Opik project name"""

    workspace: str = OPIK_WORKSPACE_DEFAULT_NAME
    """Opik workspace"""

    default_llm: str = "openai/gpt-6-luna"
    """Default LLM model name used by evaluation model factories when model is not provided."""

    api_key: Optional[str] = None
    """Opik API key. This is not required if you are running against open source Opik installation"""

    default_flush_timeout: Optional[int] = None
    """
    Maximum time to wait when flushing Opik messages queues (in seconds).
    In particular waiting happens when calling:
    * Opik().flush()
    * Opik().end()
    * flush_tracker()
    And when the process is ending.

    If it's not set - there is no timeout.
    """

    background_workers: int = 4
    """
    The amount of background threads that submit data to the backend.
    """

    file_upload_background_workers: int = 16
    """
    The amount of background threads that upload files to the backend.
    """

    console_logging_level: Literal["DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"] = (
        "INFO"
    )
    """
    Logging level for console logs.
    """

    file_logging_level: Optional[
        Literal["DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"]
    ] = None
    """
    Logging level for file logs. Is not configured - nothing is logged to the file.
    """

    logging_file: str = "opik.log"
    """
    File to write the logs to.
    """

    pytest_experiment_enabled: bool = True
    """
    If enabled, tests decorated with `llm_unit` will log data to Opik experiments
    """

    check_tls_certificate: bool = True
    """
    If enabled, TLS verification is enabled for all HTTP requests.
    """

    track_disable: bool = False
    """
    If set to True, then `@track` decorator and `track_LIBRARY(...)` integrations do not log any data.
    Any other API will continue working.

    This setting can be overridden at runtime using:
    - opik.set_tracing_active(False)  # Disable tracing
    - opik.set_tracing_active(True)   # Enable tracing
    - opik.is_tracing_active()        # Check current state
    - opik.reset_tracing_to_config_default()  # Reset to this config value

    Runtime overrides take precedence over this static configuration.

    We do not recommend disable tracking unless you only use tracking functionalities in your project because
    it might lead to unexpected results for the features that rely on spans/traces created.
    """

    sentry_enable: bool = True
    """
    If set to True, Opik will send the information about the errors to Sentry.
    """

    sentry_dsn: str = "https://343e36e96fb20701437b9188f96d6b0d@o168229.ingest.us.sentry.io/4508620148441088"  # 08.12.2026
    """
    Sentry project DSN which is used as a destination for sentry events.
    In case there is a need to update reporting rules and stop receiving events from existing users,
    current DSN should disabled in Sentry project settings, a new DSN should be created and placed here
    instead of the old one.
    """

    analytics_enable: bool = True
    """
    If set to True, Opik reports product analytics (BI) events describing which SDK
    features are used - never their payloads. Setting it to False is the way to switch
    reporting off. See `opik.analytics`.
    """

    analytics_url: str = ANALYTICS_URL_DEFAULT
    """
    Where usage analytics are sent. Comet's stats collector, which forwards them to the
    same pipeline the Opik backend reports through. It takes no credentials. Set this to
    an empty value to stop analytics being reported at all.
    """

    enable_litellm_models_monitoring: bool = True
    """
    If set to True - Opik will create llm spans for LiteLLMChatModel calls.
    It is mainly to be used in tests since litellm uses external Opik callback
    which makes HTTP requests not via the opik package.
    """

    enable_json_request_compression: bool = True
    """
    If set to True - Opik will compress the JSON request body.
    """

    request_compression_level: int = pydantic.Field(default=6, ge=0, le=9)
    """
    zlib level used when compressing JSON request bodies, 0-9.

    Python's `gzip.compress` defaults to 9, which on Opik payloads costs several times the
    CPU of level 6 for well under 1% fewer bytes. Level 1 is cheaper again but puts
    noticeably more bytes on the wire, so it suits a client that is CPU-bound rather than
    bandwidth-bound.
    """

    dataset_upload_compression_level: int = pydantic.Field(default=1, ge=0, le=9)
    """
    zlib level used when compressing dataset item uploads, 0-9.

    Lower than `request_compression_level` because a bulk upload is large enough that
    compression, not the network, sets the wall time: on a 1,500-item upload of 206.1 MiB,
    level 1 moved 283.40 items/s against 121.67 at level 6, for 77.6 MiB on the wire
    against 67.9 MiB. Paying 14.2% more bytes for 2.33x the throughput only pays off at
    that size, which is why ordinary requests keep the higher level.

    Applies to every dataset upload: a `Dataset` prepares its own request bodies whichever
    client it was built from, so this level is the one they are compressed at. Ordinary
    requests still go through the shared HTTP client at `request_compression_level`.
    """

    experiment_upload_compression_level: int = pydantic.Field(default=1, ge=0, le=9)
    """
    zlib level used when compressing experiment item bulk uploads, 0-9.

    A setting of its own rather than a share of `dataset_upload_compression_level`,
    because that one names the upload it governs: an operator tuning dataset uploads
    must not silently retune experiment ones. The value is the same and for the same
    reason -- a bulk upload is large enough that compression, not the network, sets the
    wall time. On an 8,000-record experiment fixture level 1 costs 5.7x less CPU than
    level 6 for 16.5% more bytes, and this path is CPU-bound.

    Applies to every experiment bulk upload: `batch_upload_items` prepares its own
    request bodies whichever client it was built from, so this level is the one they are
    compressed at. Ordinary requests still go through the shared HTTP client at
    `request_compression_level`.
    """

    guardrail_timeout: int = 30
    """
    Timeout for guardrail.validate calls in seconds. If response takes more than this, it will be considered failed and raises an Exception.
    """

    guardrails_url_override: Optional[str] = None
    """
    URL for the guardrails backend service.
    When set, overrides the default guardrails URL derived from url_override.
    """

    maximal_queue_size: int = 1_000_000
    """
    Specifies the maximum number of messages that can be queued for delivery when a connection error occurs or rate limiting is in effect.
    """
    maximal_queue_size_batch_factor: int = 10
    """
    Defines the factor applied to the `maximal_queue_size` to reduce the maximal message queue size when batching is enabled.
    """

    log_start_trace_span: bool = True
    """
    If set to True, both the start and end of the trace and span will be logged. This is useful for traces and spans that span long durations.
    For shorter traces/spans, it is recommended to keep this setting disabled to minimize data logging overhead.
    """

    min_base64_embedded_attachment_size: int = 256_000
    """
    Minimum size of the attachment string in bytes that will be kept embedded in the base64 string. (250KB)
    Attachments larger than this size will be extracted from inputs/outputs of spans/traces and uploaded to the Opik backend.
    """

    is_attachment_extraction_active: bool = True
    """
    If set to True, attachments larger than `min_base64_embedded_attachment_size` will be extracted from spans/traces and uploaded to the Opik backend.
    """

    max_payload_size_mb: int = 20
    """
    Per-object size limit (in MB) for the truncatable fields (``input``/``output``) of every span
    **and trace**, applied right before it is sent to the backend (after attachments have been
    extracted). An ``input`` or ``output`` over this limit - or the two together over it - is
    replaced with a truncation marker and a warning is logged. ``metadata`` is never truncated (it
    holds small routing/cost fields the backend relies on, e.g. ``thread_id`` and ``model``) and is
    not counted toward this limit; an oversized ``metadata`` is left to the server-side
    request/document guards (413/400) rather than trimmed. Set to ``0`` (or any value ``<= 0``) to
    disable truncation entirely. Log large payloads as attachments instead to avoid truncation.
    """

    connection_monitor_ping_interval: float = 10
    """
    Interval in seconds between OPIK server's connection monitoring pings.
    """

    connection_monitor_check_timeout: float = 5
    """
    Timeout in seconds for OPIK server's connection monitoring checks.
    """

    runner_poll_interval: float = 0.5
    """
    Interval in seconds between polls for new jobs while the local runner
    (`opik connect` / `opik endpoint`) is idle. Each idle poll is one request to
    the Opik server, so the default of 0.5s produces ~120 requests/minute.
    Increase this value if a corporate firewall or proxy throttles or blocks the
    sustained polling traffic (at the cost of slower job pickup).
    """

    replay_batch_size: int = 50
    """
    Number of failed messages to replay in a single batch after connection to the OPIK server is restored.
    The messages are replayed in batches to avoid overwhelming the system with too many requests at once and to control memory consumption.
    """
    replay_batch_replay_delay: float = 0.5
    """
    Delay in seconds between replaying batches of failed messages after connection to the OPIK server is restored.
    This is to control memory consumption and to avoid overwhelming the system with too many requests at once.
    """

    replay_tick_interval: float = 0.3
    """
    Interval in seconds between replay manager thread's ticks.
    This is to control the frequency of replay manager thread's operations, such as checking for status of connection to the OPIK server and replaying failed messages if connection restored.
    """

    unauthorized_message_type_retry_interval: float = 10.0
    """
    Interval in seconds between retrying unauthorized message types.
    This is to control the frequency of retrying unauthorized message types.
    """

    unauthorized_message_type_max_retry_count: Optional[int] = None
    """
    Maximum number of retries for unauthorized message types.
    This is to control the number of times unauthorized message types are retried before giving up. If None, there is no limit.
    """

    environment: Optional[str] = None
    """
    Default environment name applied to traces and spans when no explicit
    ``environment=`` argument is provided.
    Env var: OPIK_ENVIRONMENT
    """

    suppress_batching_update_warning: bool = False
    """
    Suppress the warning about potential data loss when calling .end() or .update()
    on spans/traces with batching enabled. Set to True if your updates happen well
    after creation and the warning is not relevant.
    Env var: OPIK_SUPPRESS_BATCHING_UPDATE_WARNING
    """

    prompt_cache_ttl_seconds: pydantic.PositiveInt = 300
    """
    TTL in seconds for cached prompts. Controls how long unpinned prompts are kept
    before being refreshed from the backend. Minimum value is 1.
    Env var: OPIK_PROMPT_CACHE_TTL_SECONDS
    """

    @property
    def config_file_fullpath(self) -> pathlib.Path:
        config_file_path = _resolve_config_file_path()
        return pathlib.Path(config_file_path).expanduser()

    @property
    def config_file_exists(self) -> bool:
        """
        Determines whether the configuration file exists at the specified path.
        """
        return self.config_file_fullpath.exists()

    @property
    def is_cloud_installation(self) -> bool:
        """
        Determine if the installation type is a cloud installation.
        """
        return url_helpers.get_base_url(self.url_override) == url_helpers.get_base_url(
            OPIK_URL_CLOUD
        )

    @property
    def is_localhost_installation(self) -> bool:
        return "localhost" in self.url_override

    @pydantic.field_validator("api_key", mode="before")
    @classmethod
    def _normalize_api_key(cls, value: Optional[str]) -> Optional[str]:
        """Treat a blank API key as missing.

        A blank value would look configured while the SDK sends an empty
        Authorization header, so normalize it at the root.
        """
        if value is None:
            return None
        if not isinstance(value, str):
            # Leave non-string values untouched so Pydantic's normal
            # Optional[str] validation raises a clear ValidationError
            # instead of an AttributeError from .strip().
            return value
        stripped = value.strip()
        return stripped if stripped else None

    @pydantic.model_validator(mode="after")
    def _set_url_override_from_api_key(self) -> OpikConfig:
        url_was_not_provided = (
            "url_override" not in self.model_fields_set or self.url_override is None
        )
        url_needs_configuration = self.api_key is not None and url_was_not_provided

        if not url_needs_configuration:
            return self

        assert self.api_key is not None
        opik_api_key_ = opik_api_key.parse_api_key(self.api_key)

        if opik_api_key_ is not None and opik_api_key_.base_url is not None:
            self.url_override = urllib.parse.urljoin(
                opik_api_key_.base_url, "opik/api/"
            )

        return self

    def save_to_file(self) -> None:
        """
        Save configuration to a file

        Raises:
            OSError: If there is an issue writing to the file.
        """
        config_file_content = configparser.ConfigParser(interpolation=None)

        config_file_content["opik"] = {
            "url_override": self.url_override,
            "workspace": self.workspace,
            "project_name": self.project_name,
        }

        if self.api_key is not None:
            config_file_content["opik"]["api_key"] = self.api_key

        try:
            with open(
                self.config_file_fullpath, mode="w+", encoding="utf-8"
            ) as config_file:
                config_file_content.write(config_file)
        except OSError as e:
            LOGGER.error(f"Failed to save configuration: {e}")
            raise

    def as_dict(self, mask_api_key: bool) -> Dict[str, Any]:
        """
        Retrieves the current configuration with the API key value masked.
        """
        current_values = self.model_dump()
        if current_values.get("api_key") is not None and mask_api_key:
            current_values["api_key"] = "*** HIDDEN ***"
        return current_values

    def check_for_known_misconfigurations(
        self, show_misconfiguration_message: bool = False
    ) -> bool:
        """
        Attempts to detects if Opik is misconfigured and optionally displays
        a corresponding error message.
        Works only for Opik cloud and OSS localhost installations.

        Parameters:
        show_misconfiguration_message : A flag indicating whether to display detailed error messages if the configuration
            is determined to be misconfigured. Defaults to False.
        """
        if "pytest" in sys.modules:
            return False

        is_misconfigured_flag, error_message = (
            self.get_misconfiguration_detection_results()
        )

        if is_misconfigured_flag:
            if show_misconfiguration_message:
                print()
                LOGGER.error(
                    "========================\n"
                    f"{error_message}\n"
                    "==============================\n"
                )
            return True

        return False

    def get_misconfiguration_detection_results(self) -> Tuple[bool, Optional[str]]:
        """
        Tries detecting misconfigurations for either cloud or localhost environments.
        The detection will not work for any other kind of installation.

        Returns:
            Tuple[bool, Optional[str]]: A tuple where the first element indicates
            whether the configuration is misconfigured (True for misconfigured, False for valid).
            The second element is an optional string that contains
            an error message if there is a configuration issue, or None if the
            configuration is valid.
        """
        is_misconfigured_for_cloud_flag, error_message = (
            self._is_misconfigured_for_cloud()
        )
        if is_misconfigured_for_cloud_flag:
            return True, error_message

        is_misconfigured_for_localhost_flag, error_message = (
            self._is_misconfigured_for_localhost()
        )
        if is_misconfigured_for_localhost_flag:
            return True, error_message

        return False, None

    def _is_misconfigured_for_cloud(self) -> Tuple[bool, Optional[str]]:
        """
        Determines if the current Opik configuration is misconfigured for cloud logging.

        Returns:
            Tuple[bool, Optional[str]]: A tuple where the first element is a boolean indicating if
            the configuration is misconfigured for cloud logging, and the second element is either
            an error message indicating the reason for misconfiguration or None.
        """
        api_key_configured = self.api_key is not None
        tracking_disabled = self.track_disable

        if (
            self.is_cloud_installation
            and (not api_key_configured)
            and (not tracking_disabled)
        ):
            error_message = (
                "The API key must be specified to log data to https://www.comet.com/opik.\n"
                "You can use `opik configure` CLI command to configure your environment for logging.\n"
                "See the configuration details in the docs: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration.\n"
            )
            return True, error_message

        return False, None

    def _is_misconfigured_for_localhost(self) -> Tuple[bool, Optional[str]]:
        """
        Determines if the current setup is misconfigured for a local open-source installation.

        Returns:
            Tuple[bool, Optional[str]]: A tuple where the first element is a boolean indicating if
            the configuration is misconfigured for local logging, and the second element is either
            an error message indicating the reason for misconfiguration or None.
        """

        workspace_is_default = self.workspace == OPIK_WORKSPACE_DEFAULT_NAME
        tracking_disabled = self.track_disable

        if (
            self.is_localhost_installation
            and (not workspace_is_default)
            and (not tracking_disabled)
        ):
            error_message = (
                "Open source installations do not support workspace specification. Only `default` is available.\n"
                "See the configuration details in the docs: https://www.comet.com/docs/opik/tracing/advanced/sdk_configuration\n"
                "If you need advanced workspace management - you may consider using our cloud offer (https://www.comet.com/site/pricing/)\n"
                "or contact our team for purchasing and setting up a self-hosted installation.\n"
            )
            return True, error_message

        return False, None


def update_session_config(key: str, value: Any) -> None:
    _SESSION_CACHE_DICT[key] = value


def get_from_user_inputs(**user_inputs: Any) -> OpikConfig:
    """
    Instantiates an OpikConfig using provided user inputs.
    """
    cleaned_user_inputs = dict_utils.remove_none_from_dict(user_inputs)

    return OpikConfig(**cleaned_user_inputs)
