"""An experiment export must keep every item of the experiment.

``Experiment.get_items()`` stops at 10,000 items by default.
"""

import json
from unittest import mock

from opik.cli.exports import experiment as experiment_module

from ...testlib import fake_compare_view

# One past the 10,000 items get_items() returns by default.
ITEMS_COUNT = 10_001


def test_export_experiment__experiment_past_10000_items__every_item_and_trace_exported(
    tmp_path,
):
    client = mock.MagicMock()
    client.get_experiment_by_id.return_value = (
        fake_compare_view.experiment_served_by_compare_view(ITEMS_COUNT)
    )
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
