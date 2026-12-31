"""Unit tests for stream_dataset_items() in rest_operations."""

from types import SimpleNamespace
from unittest.mock import Mock, patch

import httpx
import pytest

from opik.api_objects.dataset import rest_operations
from opik.rest_client_configurator import public_methods_patcher, retry_decorator
from opik.rest_api.types import dataset_item as rest_dataset_item

_SHADOW_WARNING = (
    "Dataset item data contains keys that shadow DatasetItem fields and will be ignored: %s. "
    "Rename these keys in your dataset to preserve them."
)


def _make_rest_item(item_id: str, data: dict) -> rest_dataset_item.DatasetItem:
    return rest_dataset_item.DatasetItem(
        id=item_id,
        source="sdk",
        data=data,
    )


def test_stream_dataset_items__colliding_id_key__uses_real_id_and_warns():
    real_id = "real-uuid-1234"
    rest_item = _make_rest_item(real_id, {"id": "COLLISION", "question": "What?"})

    mock_rest_client = Mock()

    with (
        patch(
            "opik.api_objects.dataset.rest_operations.rest_stream_parser.read_and_parse_stream",
            side_effect=[[rest_item], []],
        ),
        patch.object(rest_operations.LOGGER, "warning") as mock_warn,
    ):
        items = list(
            rest_operations.stream_dataset_items(
                rest_client=mock_rest_client,
                dataset_name="test-dataset",
                project_name=None,
            )
        )

    assert len(items) == 1
    assert items[0].id == real_id

    mock_warn.assert_called_once_with(_SHADOW_WARNING, ["id"])


def test_stream_dataset_items__colliding_id_key__warning_emitted_only_once():
    """Warning is logged once per stream even when multiple items have the collision."""
    items_data = [
        _make_rest_item(f"uuid-{i}", {"id": f"hotpot-{i}", "question": "Q?"})
        for i in range(3)
    ]

    mock_rest_client = Mock()

    with (
        patch(
            "opik.api_objects.dataset.rest_operations.rest_stream_parser.read_and_parse_stream",
            side_effect=[items_data, []],
        ),
        patch.object(rest_operations.LOGGER, "warning") as mock_warn,
    ):
        result = list(
            rest_operations.stream_dataset_items(
                rest_client=mock_rest_client,
                dataset_name="test-dataset",
                project_name=None,
            )
        )

    assert len(result) == 3
    mock_warn.assert_called_once_with(_SHADOW_WARNING, ["id"])


def test_stream_dataset_items__stopped_backend__batch_retried_once_not_nine_times():
    # _fetch_batch is already wrapped in opik_rest_retry; the patched
    # streaming method inside it must not retry as well.
    calls = {"n": 0}

    class Datasets:
        def stream_dataset_items(self, **kwargs):
            calls["n"] += 1
            raise httpx.ConnectError("backend stopped")
            yield  # pragma: no cover - makes this a generator function

    datasets = Datasets()
    public_methods_patcher.patch(
        datasets,
        lambda method: retry_decorator.opik_rest_retry(method).retry_with(
            sleep=lambda _: None
        ),
    )

    with (
        patch("tenacity.nap.time.sleep", lambda _: None),
        pytest.raises(httpx.ConnectError),
    ):
        list(
            rest_operations.stream_dataset_items(
                rest_client=SimpleNamespace(datasets=datasets),
                dataset_name="test-dataset",
                project_name=None,
            )
        )

    assert calls["n"] == 3
