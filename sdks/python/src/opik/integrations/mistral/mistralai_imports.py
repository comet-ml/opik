import importlib.metadata

import opik.semantic_version as semantic_version

# mistralai 2.0 moved the client from the top-level package to
# mistralai.client, and the models to mistralai.client.models.
IS_MISTRALAI_2_OR_LATER = (
    semantic_version.SemanticVersion.parse(importlib.metadata.version("mistralai"))
    >= "2.0.0"
)

if IS_MISTRALAI_2_OR_LATER:
    from mistralai.client import Mistral, models
else:
    from mistralai import Mistral, models

__all__ = ["IS_MISTRALAI_2_OR_LATER", "Mistral", "models"]
