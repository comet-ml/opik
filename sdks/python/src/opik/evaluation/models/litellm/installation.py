import importlib.metadata
import types

import opik.semantic_version as semantic_version

MINIMUM_LITELLM_VERSION = "1.79.2"
INSTALL_COMMAND = 'pip install "opik[evaluation]"'


def import_litellm() -> types.ModuleType:
    try:
        import litellm
    except ModuleNotFoundError as error:
        if error.name != "litellm":
            raise
        raise ImportError(
            "LiteLLM is required for LLM-as-a-judge metrics and other Opik features "
            "that call an LLM, but it is not installed. "
            f"Install it with `{INSTALL_COMMAND}`."
        ) from None

    _assert_supported_version()
    return litellm


def _assert_supported_version() -> None:
    try:
        installed_version = importlib.metadata.version("litellm")
        is_supported = (
            semantic_version.SemanticVersion.parse(installed_version)  # type: ignore
            >= MINIMUM_LITELLM_VERSION
        )
    except (importlib.metadata.PackageNotFoundError, TypeError, ValueError):
        return

    if not is_supported:
        raise ImportError(
            f"Opik requires litellm>={MINIMUM_LITELLM_VERSION}, but version "
            f"{installed_version} is installed. "
            f"Upgrade it with `{INSTALL_COMMAND} --upgrade`."
        )
