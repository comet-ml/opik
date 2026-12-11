"""A real ``Experiment`` whose only fake is the Compare view HTTP call.

``Experiment.get_items()`` reads the Compare view page by page, so serving it
here runs the paged read as it does against a backend.
"""

import json
import types
from typing import Any, Dict, List, Optional
from unittest import mock

from opik.api_objects.experiment import experiment, experiments_client

EXPERIMENT_ID = "experiment-id"


class CompareViewHttpClient:
    """Serves the Compare view of an experiment of ``items_count`` items."""

    def __init__(self, items_count: int, feedback_scores: List[Dict[str, Any]]) -> None:
        self._items_count = items_count
        self._feedback_scores = feedback_scores

    def request(self, path: str, *, method: str, params: Dict[str, Any]) -> Any:
        start = (params["page"] - 1) * params["size"]
        content = [
            {
                "id": f"dataset-item-{index}",
                "data": {"input": index},
                "experiment_items": [
                    {
                        "id": f"experiment-item-{index}",
                        "experiment_id": EXPERIMENT_ID,
                        "trace_id": f"trace-{index}",
                        "dataset_item_id": f"dataset-item-{index}",
                        "output": {"output": "done"},
                        "feedback_scores": self._feedback_scores,
                    }
                ],
            }
            for index in range(start, min(start + params["size"], self._items_count))
        ]
        body = json.dumps({"content": content, "total": self._items_count})
        return types.SimpleNamespace(
            status_code=200, content=body.encode("utf-8"), text=body, headers={}
        )


def experiment_served_by_compare_view(
    items_count: int,
    feedback_scores: Optional[List[Dict[str, Any]]] = None,
    metadata: Optional[Dict[str, Any]] = None,
) -> experiment.Experiment:
    rest_client = mock.Mock()
    rest_client._client_wrapper.httpx_client = CompareViewHttpClient(
        items_count, feedback_scores or []
    )
    rest_client.datasets.get_dataset_by_identifier.return_value = types.SimpleNamespace(
        id="dataset-id"
    )
    rest_client.experiments.get_experiment_by_id.return_value = types.SimpleNamespace(
        name="experiment-name", metadata=metadata, prompt_versions=[]
    )
    return experiment.Experiment(
        id=EXPERIMENT_ID,
        name="experiment-name",
        dataset_name="dataset-name",
        rest_client=rest_client,
        streamer=mock.Mock(),
        experiments_client=experiments_client.ExperimentsClient(rest_client),
    )
