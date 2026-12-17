from unittest import mock

import pytest

from opik.api_objects import opik_client
from opik.api_objects.dataset import dataset
from opik.evaluation.resume import checkpoint as resume_checkpoint
from opik.rest_api.types.dataset_version_public import DatasetVersionPublic


@pytest.fixture(autouse=True)
def _isolate_from_real_backend(fake_backend):
    """Route every evaluation unit test through the in-memory backend emulator.

    Many evaluation paths instantiate tracked metrics (``track=True`` by
    default), which install an ``opik.track`` decorator that produces traces
    via the global streamer. Without this fixture, tests that never opt into
    ``fake_backend`` would build a real HTTP streamer and spam the test output
    with 401s when the pipeline tries to push to a non-existent backend.

    Tests that inspect traces still declare ``fake_backend`` in their signature;
    pytest resolves the same fixture instance in both places.
    """
    return fake_backend


@pytest.fixture(autouse=True)
def _isolate_resume_checkpoint_writes(monkeypatch):
    """
    Prevent evaluator unit tests from touching ``~/.opik/resume/*.json``.

    Evaluator tests pass mocked experiments whose ``id`` attribute is a
    ``Mock`` — serializing that into a checkpoint JSON file would fail. We
    no-op the writer at the resume.checkpoint level so the integration glue
    can keep its production code path unchanged.

    Tests under ``tests/unit/evaluation/resume/`` override this fixture (see
    ``tests/unit/evaluation/resume/conftest.py``) since they exercise the
    checkpoint module directly.
    """
    monkeypatch.setattr(
        resume_checkpoint, "write_checkpoint", lambda *args, **kwargs: None
    )


@pytest.fixture(autouse=True)
def _isolate_dereferenced_workspace(monkeypatch):
    """
    Prevent evaluator unit tests from resolving the workspace over the network.

    ``Opik._dereferenced_workspace()`` calls the real REST API
    (``check.get_workspace_name()``) whenever the client's configured workspace
    is still the "default" placeholder, which every evaluator test client is.
    Without this, logging the experiment URL after evaluate() triggers a live,
    unauthenticated request that fails with a 401.
    """
    monkeypatch.setattr(
        opik_client.Opik, "_dereferenced_workspace", lambda self: self._workspace
    )


@pytest.fixture
def nonempty_dataset_version_with_mock_stream():
    rest_client = mock.Mock()
    stream = rest_client.datasets.stream_dataset_items
    stream.return_value = iter(
        [b'{"id":"fixture-item","source":"sdk","data":{"q":"fixture"}}\n']
    )
    version = dataset.DatasetVersion(
        dataset_name="fixture-dataset",
        dataset_id="fixture-dataset-id",
        rest_client=rest_client,
        version_info=DatasetVersionPublic(
            id="fixture-version-id",
            version_hash="fixture-version-hash",
            version_name="v1",
            items_total=1,
        ),
        project_name="fixture-project",
    )
    return version, stream
