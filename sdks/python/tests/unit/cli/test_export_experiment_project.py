import json
from types import SimpleNamespace
from unittest import mock

import pytest
from click.testing import CliRunner

from opik import exceptions
from opik.api_objects import opik_client
from opik.api_objects.experiment import experiment_item
from opik.cli.exports import all as all_module
from opik.cli.exports import experiment as experiment_module
from opik.cli.main import cli


@pytest.mark.parametrize("project", ["A", "B"])
@pytest.mark.parametrize("mode", ["name", "id", "all"])
def test_experiment_export__selected_project__exports_child_spans(
    tmp_path, monkeypatch, project, mode
):
    client = object.__new__(opik_client.Opik)
    client._project_name = "A"
    client._rest_client = mock.MagicMock()
    experiment = mock.MagicMock()
    experiment.id = "experiment-id"
    experiment.name = "NAME"
    experiment.dataset_name = None
    experiment.get_experiment_data.return_value = SimpleNamespace(prompt_versions=[])
    experiment.get_items.return_value = [
        experiment_item.ExperimentItemContent(
            id="item-id",
            dataset_item_id="dataset-item-id",
            trace_id="trace-id",
            dataset_item_data={},
            evaluation_task_output={},
            feedback_scores=[],
        )
    ]

    def get_experiment_by_id(value):
        if value == experiment.id:
            return experiment
        raise exceptions.ExperimentNotFound("not found")

    client.get_experiment_by_id = mock.Mock(side_effect=get_experiment_by_id)
    client.get_experiments_by_name = mock.Mock(return_value=[experiment])
    client.get_trace_content = mock.Mock(
        return_value=mock.Mock(model_dump=lambda: {"id": "trace-id"})
    )
    calls = []

    def search_spans(**kwargs):
        calls.append(kwargs)
        return (
            [mock.Mock(model_dump=lambda: {"id": "child-span-id"})]
            if kwargs["project_name"] == project
            else []
        )

    monkeypatch.setattr(
        opik_client.search_helpers, "search_spans_with_filters", search_spans
    )
    monkeypatch.setattr(experiment_module.opik, "Opik", mock.Mock(return_value=client))
    monkeypatch.setattr(
        experiment_module,
        "prepare_project_export_dir",
        lambda *args: ("project-id", tmp_path),
    )
    monkeypatch.setattr(
        all_module, "prepare_project_export_dir", lambda *args: ("project-id", tmp_path)
    )
    monkeypatch.setattr(
        all_module, "_paginate_experiments", lambda *args: iter([experiment])
    )
    if mode == "all":
        args = ["all", "--include", "experiments"]
    else:
        args = ["experiment", "NAME" if mode == "name" else experiment.id]
    result = CliRunner().invoke(
        cli, ["export", "default", project, *args, "--path", str(tmp_path)]
    )
    assert result.exit_code == 0, (result.output, result.exception)
    data = json.loads((tmp_path / "trace_trace-id.json").read_text())
    print(
        f"mode={mode} project={project} outgoing={calls[0]['project_name']} span_ids={[span['id'] for span in data['spans']]}"
    )
    assert data["project_name"] == project
    assert calls[0]["project_name"] == project
    assert calls[0]["max_results"] == 1000
    assert calls[0]["truncate"] is False
    assert [span["id"] for span in data["spans"]] == ["child-span-id"]
