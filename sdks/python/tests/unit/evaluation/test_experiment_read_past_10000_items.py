"""Evaluation paths that read an experiment back must read all of its items.

``Experiment.get_items()`` stops at 10,000 items by default. The experiment is
real here and only its HTTP call is faked, so the paged read runs as it does
against a backend.
"""

import json
import types
from typing import Any, Dict
from unittest import mock

from opik import evaluation
from opik.api_objects import opik_client
from opik.api_objects.dataset import dataset_item
from opik.api_objects.experiment import experiment, experiments_client
from opik.evaluation import rest_operations
from opik.evaluation.engine import engine
from opik.evaluation.metrics import score_result
from opik.evaluation.resume import state

# One past the 10,000 items get_items() returns by default.
ITEMS_COUNT = 10_001


class _CompareViewHttpClient:
    """Serves the Compare view of an experiment whose every trial completed."""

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
                        "feedback_scores": [{"name": "metric", "value": 1.0}],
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
    resume_state = {
        "schema_version": 1,
        "resumable": True,
        "default_runs_per_item": 1,
        "dataset_filter_string": None,
        "dataset_version_name": "v1",
        "nb_samples": None,
        "requires_local_checkpoint": False,
    }
    rest_client = mock.Mock()
    rest_client._client_wrapper.httpx_client = _CompareViewHttpClient()
    rest_client.datasets.get_dataset_by_identifier.return_value = types.SimpleNamespace(
        id="dataset-id"
    )
    rest_client.experiments.get_experiment_by_id.return_value = types.SimpleNamespace(
        name="experiment-name",
        metadata={state.RESUME_METADATA_KEY: json.dumps(resume_state)},
    )
    return experiment.Experiment(
        id="experiment-id",
        name="experiment-name",
        dataset_name="dataset-name",
        rest_client=rest_client,
        streamer=mock.Mock(),
        experiments_client=experiments_client.ExperimentsClient(rest_client),
    )


def _dataset() -> mock.Mock:
    items = [{"id": f"dataset-item-{index}"} for index in range(ITEMS_COUNT)]
    dataset_ = mock.Mock()
    dataset_.id = "dataset-id"
    dataset_.name = "dataset-name"
    dataset_.get_items.return_value = items
    dataset_.dataset_items_count = ITEMS_COUNT
    dataset_.__internal_api__stream_items_as_dataclasses__ = mock.Mock(
        side_effect=lambda *args, **kwargs: iter(
            dataset_item.DatasetItem(id=item["id"]) for item in items
        )
    )
    dataset_.get_version_view.return_value = dataset_
    return dataset_


def _count_test_results(test_results):
    return [score_result.ScoreResult(name="test_results", value=len(test_results))]


def test_evaluate_resume__experiment_past_10000_items__no_completed_trial_rerun():
    task = mock.Mock(return_value={"output": "done"})

    with (
        mock.patch.object(
            opik_client.Opik, "get_experiment_by_id", return_value=_experiment()
        ),
        mock.patch.object(opik_client.Opik, "get_dataset", return_value=_dataset()),
    ):
        result = evaluation.evaluate_resume(
            "experiment-id",
            task=task,
            experiment_scoring_functions=[_count_test_results],
            verbose=0,
        )

    task.assert_not_called()
    assert len(result.test_results) == ITEMS_COUNT
    assert result.experiment_scores[0].value == ITEMS_COUNT


def test_evaluate_experiment__experiment_past_10000_items__every_item_scored():
    with (
        mock.patch.object(
            opik_client.Opik, "get_experiment_by_id", return_value=_experiment()
        ),
        mock.patch.object(opik_client.Opik, "get_dataset", return_value=_dataset()),
        mock.patch.object(
            rest_operations, "get_trace_project_name", return_value="project-name"
        ),
        mock.patch.object(
            engine.EvaluationEngine,
            "score_test_cases",
            side_effect=lambda test_cases, **kwargs: [
                mock.Mock(score_results=[]) for _ in test_cases
            ],
        ),
    ):
        result = evaluation.evaluate_experiment(
            experiment_name="experiment-name",
            experiment_id="experiment-id",
            scoring_metrics=[],
            experiment_scoring_functions=[_count_test_results],
            verbose=0,
        )

    assert len(result.test_results) == ITEMS_COUNT
    assert result.experiment_scores[0].value == ITEMS_COUNT
