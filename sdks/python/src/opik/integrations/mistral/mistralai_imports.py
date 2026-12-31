import importlib.metadata

import mistralai

import opik.semantic_version as semantic_version


def _is_mistralai_2_or_later() -> bool:
    try:
        installed_version = importlib.metadata.version("mistralai")
    except importlib.metadata.PackageNotFoundError:
        # No distribution metadata (e.g. a vendored copy). mistralai 2.0
        # dropped the top-level client export, so check for it instead.
        return not hasattr(mistralai, "Mistral")

    return semantic_version.SemanticVersion.parse(installed_version) >= "2.0.0"


# mistralai 2.0 moved the client from the top-level package to
# mistralai.client, and the models to mistralai.client.models.
IS_MISTRALAI_2_OR_LATER = _is_mistralai_2_or_later()

if IS_MISTRALAI_2_OR_LATER:
    from mistralai.client import Mistral, models
else:
    from mistralai import Mistral, models

__all__ = ["IS_MISTRALAI_2_OR_LATER", "Mistral", "models"]
