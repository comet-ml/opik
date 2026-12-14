from __future__ import annotations


import pytest

import opik_optimizer
from opik import Dataset
from .utils import (
    E2E_MODEL,
    E2E_MODEL_PARAMETERS,
    dataset_helpers,
    MultiPromptTestAgent,
)


@pytest.fixture(scope="session")
def tiny_dataset(setup_environment) -> Dataset | None:  # type: ignore
    """Shared tiny dataset for e2e optimizer tests."""
    dataset_helpers.remove_old_datasets(["tiny_test_train"])
    try:
        return opik_optimizer.datasets.tiny_test()
    except Exception as exc:  # pragma: no cover
        # This dataset helper may download assets (e.g., from HuggingFace). In offline
        # environments (CI sandboxes, airplane mode), fail gracefully by skipping.
        pytest.skip(f"tiny_test dataset unavailable (likely offline): {exc}")


@pytest.fixture
def multi_prompt_agent() -> MultiPromptTestAgent:
    """Shared agent for running multi-prompt optimizer e2e tests."""
    return MultiPromptTestAgent(
        model=E2E_MODEL,
        model_parameters={**E2E_MODEL_PARAMETERS, "temperature": 0.7},
    )
