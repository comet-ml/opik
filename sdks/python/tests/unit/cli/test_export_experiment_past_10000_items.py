"""An experiment export must keep every item of the experiment.

``Experiment.get_items()`` stops at 10,000 items by default. The experiment is
real here and only its HTTP call is faked, so the paged read runs as it does
against a backend.
"""

import json
import types
from typing import Any, Dict
from unittest import mock

from opik.api_objects.experiment import experiment, experiments_client
from opik.cli.exports import experiment as experiment_module

# One past the 10,000 items get_items() returns by default.
ITEMS_COUNT = 10_001


class _CompareViewHttpClient:
    """Serves the Compare view of an experiment of ITEMS_COUNT items."""

    def request(self, path: str, *, method: str, params: Dict[str, Any]) -> Any:
        start = (params["page"] - 1) * params["size"]
        content = [
            {
                "id": f"dataset-item-{index}",
                "data": {"input": index},
                "experiment_items": [
                    {
                        "id": f"experiment-item-{index}",
                        "experiment_id": "experiment-id",
                        "trace_id": f"trace-{index}",
                        "dataset_item_id": f"dataset-item-{index}",
                        "output": {"output": "done"},
                        "feedback_scores": [],
                    }
                ],
            }
            for index in range(start, min(start + params["size"], ITEMS_COUNT))
        ]
        body = json.dumps({"content": content, "total": ITEMS_COUNT})
        return types.SimpleNamespace(
            status_code=200, content=body.encode("utf-8"), text=body, headers={}
        )


def _experiment() -> experiment.Experiment:
    rest_client = mock.Mock()
    rest_client._client_wrapper.httpx_client = _CompareViewHttpClient()
    rest_client.datasets.get_dataset_by_identifier.return_value = types.SimpleNamespace(
        id="dataset-id"
    )
    rest_client.experiments.get_experiment_by_id.return_value = types.SimpleNamespace(
        name="experiment-name", metadata=None, prompt_versions=[]
    )
    return experiment.Experiment(
        id="experiment-id",
        name="experiment-name",
        dataset_name="dataset-name",
        rest_client=rest_client,
        streamer=mock.Mock(),
        experiments_client=experiments_client.ExperimentsClient(rest_client),
    )


def test_export_experiment__experiment_past_10000_items__every_item_and_trace_exported(
    tmp_path,
):
    client = mock.MagicMock()
    client.get_experiment_by_id.return_value = _experiment()
    fetched_trace_ids = set()

    def fetch_trace_data(client_, trace_id, *args, **kwargs):
        fetched_trace_ids.add(trace_id)
        return trace_id, {"trace": {"id": trace_id}, "spans": []}

    with (
        mock.patch.object(experiment_module.opik, "Opik", return_value=client),
        mock.patch.object(
            experiment_module,
            "prepare_project_export_dir",
            return_value=("project-id", tmp_path),
        ),
        mock.patch.object(
            experiment_module, "export_experiment_datasets", return_value=(1, 0, 0)
        ),
        mock.patch.object(
            experiment_module, "_fetch_trace_data", side_effect=fetch_trace_data
        ),
    ):
        experiment_module.export_experiment_by_name_or_id(
            "experiment-id",
            "ws",
            "proj",
            str(tmp_path),
            None,
            None,
            False,
            False,
            "json",
        )

    exported = json.loads(
        next(tmp_path.rglob("experiment_experiment-id.json")).read_text()
    )
    assert len(exported["items"]) == ITEMS_COUNT
    assert fetched_trace_ids == {f"trace-{index}" for index in range(ITEMS_COUNT)}
