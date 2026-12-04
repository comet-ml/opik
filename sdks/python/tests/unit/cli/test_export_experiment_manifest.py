"""Tests that each experiment export closes every manifest_<id>.db it opens.

export_experiment_by_name_or_id is also checked for leftover -wal/-shm files, and
export_experiment_by_id for logging a failed close without masking its own error.
"""

import concurrent.futures
import sqlite3
from unittest.mock import MagicMock, patch

import pytest

from opik.api_objects.experiment import experiment_item
from opik.cli import export_manifest
from opik.cli.exports import all as all_module
from opik.cli.exports import experiment as experiment_module


@pytest.fixture
def opened_manifests():
    """Record each ExportManifest the export opens; close them all at teardown."""
    manifests = []

    def open_manifest(*args, **kwargs):
        manifest = export_manifest.ExportManifest(*args, **kwargs)
        manifests.append(manifest)
        return manifest

    with patch.object(experiment_module, "ExportManifest", side_effect=open_manifest):
        yield manifests

    for manifest in manifests:
        manifest.close()


def _make_experiment(experiment_id, trace_id, items_error=None):
    experiment = MagicMock()
    experiment.id = experiment_id
    experiment.name = "exp"
    experiment.dataset_name = None
    experiment.get_experiment_data.return_value.prompt_versions = []
    experiment.get_items.side_effect = items_error
    experiment.get_items.return_value = [
        experiment_item.ExperimentItemContent(
            id=f"item-{experiment_id}",
            dataset_item_id=f"dataset-item-{experiment_id}",
            trace_id=trace_id,
            dataset_item_data={},
            evaluation_task_output={},
            feedback_scores=[],
        )
    ]
    return experiment


def _make_client(*experiments):
    """Return a client that finds each experiment by ID and all of them by name."""
    client = MagicMock()
    client.get_experiment_by_id.side_effect = {e.id: e for e in experiments}.get
    client.get_experiments_by_name.return_value = list(experiments)
    return client


def _is_open(manifest):
    try:
        manifest.get_format()
    except sqlite3.ProgrammingError:
        return False
    return True


def _assert_closed(manifest):
    assert not _is_open(manifest)


class TestExportExperimentByIdClosesManifest:
    def test_export_experiment_by_id__experiment_not_found__manifest_closed(
        self, tmp_path, opened_manifests
    ):
        result = experiment_module.export_experiment_by_id(
            _make_client(), tmp_path, "proj", "e1", None, False, False, "json"
        )

        assert result == ({"datasets": 0, "prompts": 0, "traces": 0}, 0, None)
        (manifest,) = opened_manifests
        _assert_closed(manifest)

    @pytest.mark.parametrize(
        "items_error",
        [RuntimeError("no items"), KeyboardInterrupt()],
        ids=["error", "ctrl_c"],
    )
    def test_export_experiment_by_id__get_items_raises__manifest_closed(
        self, tmp_path, opened_manifests, items_error
    ):
        client = _make_client(_make_experiment("e1", "t1", items_error))

        with pytest.raises(type(items_error)):
            experiment_module.export_experiment_by_id(
                client, tmp_path, "proj", "e1", None, False, False, "json"
            )

        (manifest,) = opened_manifests
        _assert_closed(manifest)

    def test_export_experiment_by_id__close_fails__original_error_raised(
        self, tmp_path, opened_manifests
    ):
        client = _make_client(_make_experiment("e1", "t1", RuntimeError("no items")))
        real_close = export_manifest.ExportManifest.close

        def close_then_fail(manifest):
            # Release the connection so it does not leak past the test, then fail.
            real_close(manifest)
            raise sqlite3.OperationalError("disk I/O error")

        with (
            patch.object(
                export_manifest.ExportManifest,
                "close",
                autospec=True,
                side_effect=close_then_fail,
            ) as mock_close,
            patch.object(experiment_module.LOGGER, "warning") as mock_warning,
            pytest.raises(RuntimeError, match="no items"),
        ):
            experiment_module.export_experiment_by_id(
                client, tmp_path, "proj", "e1", None, False, False, "json"
            )

        mock_close.assert_called_once()
        mock_warning.assert_called_once()
        assert mock_warning.call_args.args[0].startswith(
            "Failed to close the export manifest"
        )


def _run_export_command(command, client, tmp_path, trace_export_name, **trace_export):
    """Run *command* for "e1"; return the trace export mock and its sys.exit code."""
    with (
        patch.object(experiment_module.opik, "Opik", return_value=client),
        patch.object(
            experiment_module,
            "prepare_project_export_dir",
            return_value=("pid", tmp_path),
        ),
        patch.object(
            experiment_module, trace_export_name, **trace_export
        ) as mock_trace_export,
    ):
        try:
            command("e1", "ws", "proj", str(tmp_path), None, None, False, False, "json")
        except SystemExit as e:
            return mock_trace_export, e.code
    return mock_trace_export, None


class TestExportExperimentByNameOrIdClosesManifest:
    def _export_by_name_or_id(self, tmp_path, **trace_export):
        return _run_export_command(
            experiment_module.export_experiment_by_name_or_id,
            _make_client(_make_experiment("e1", "t1")),
            tmp_path,
            "export_traces_by_ids",
            **trace_export,
        )

    @pytest.mark.parametrize(
        "trace_export, expected_exit_code",
        [
            ({"return_value": (1, 0, 0)}, None),
            ({"return_value": (0, 0, 1)}, 1),
            ({"side_effect": RuntimeError("unexpected failure")}, 1),
        ],
        ids=["clean_run", "trace_failure", "exception_during_trace_export"],
    )
    def test_export_experiment_by_name_or_id__any_outcome__manifest_closed(
        self, tmp_path, opened_manifests, trace_export, expected_exit_code
    ):
        mock_export, exit_code = self._export_by_name_or_id(tmp_path, **trace_export)

        assert exit_code == expected_exit_code
        (manifest,) = opened_manifests
        assert mock_export.call_args.kwargs["manifest"] is manifest
        _assert_closed(manifest)

    def test_export_experiment_by_name_or_id__export_ends__no_wal_or_shm_left(
        self, tmp_path, opened_manifests
    ):
        side_files_during_export = []

        def fake_export_traces(*args, **kwargs):
            manifest_file = kwargs["manifest"].manifest_file
            side_files_during_export.extend(
                p.name for p in manifest_file.parent.glob(manifest_file.name + "-*")
            )
            return (1, 0, 0)

        _, exit_code = self._export_by_name_or_id(
            tmp_path, side_effect=fake_export_traces
        )

        assert exit_code is None
        (manifest,) = opened_manifests
        manifest_file = manifest.manifest_file
        # The manifest runs in WAL mode, so both side files exist while the trace
        # export uses it; closing the last connection checkpoints and deletes them.
        assert sorted(side_files_during_export) == [
            manifest_file.name + "-shm",
            manifest_file.name + "-wal",
        ]
        assert list(manifest_file.parent.glob(manifest_file.name + "-*")) == []
        assert manifest_file.exists()


class TestExportExperimentByNameClosesManifests:
    @pytest.mark.parametrize(
        "second_items_error, expected_exit_code",
        [(None, None), (RuntimeError("no items"), 1)],
        ids=["clean_run", "second_experiment_fails"],
    )
    def test_export_experiment_by_name__any_outcome__all_manifests_closed(
        self, tmp_path, opened_manifests, second_items_error, expected_exit_code
    ):
        client = _make_client(
            _make_experiment("e1", "t1"),
            _make_experiment("e2", "t2", second_items_error),
        )

        _, exit_code = _run_export_command(
            experiment_module.export_experiment_by_name,
            client,
            tmp_path,
            "export_collected_trace_ids",
            return_value=(2, 0, 0),
        )

        assert exit_code == expected_exit_code
        assert len(opened_manifests) == 2
        for manifest in opened_manifests:
            _assert_closed(manifest)


class TestExportAllExperimentsClosesManifests:
    def _export_all(self, tmp_path, as_completed):
        """Export e1 and e2, reading results through *as_completed*; return the
        result and the trace export mock."""
        experiments = [_make_experiment("e1", "t1"), _make_experiment("e2", "t2")]
        with (
            patch.object(all_module, "_paginate_experiments", return_value=experiments),
            patch.object(all_module, "as_completed", side_effect=as_completed),
            patch.object(
                all_module, "export_collected_trace_ids", return_value=(2, 0, 0)
            ) as mock_export,
        ):
            result = all_module._export_all_experiments(
                client=_make_client(*experiments),
                project_dir=tmp_path,
                project_name="proj",
                project_id=None,
                experiments_dir=tmp_path / "experiments",
                max_results=None,
                force=False,
                debug=False,
                format="json",
            )
        return result, mock_export

    def test_export_all_experiments__results_not_read_yet__manifests_already_closed(
        self, tmp_path, opened_manifests
    ):
        open_before_results_read = []

        def read_results_after_all_exports_end(futures):
            concurrent.futures.wait(futures)
            open_before_results_read.extend(m for m in opened_manifests if _is_open(m))
            return concurrent.futures.as_completed(futures)

        result, mock_export = self._export_all(
            tmp_path, as_completed=read_results_after_all_exports_end
        )

        assert result == (2, 0, 2, 0, 0, False)
        # The trace IDs are read from each manifest before it is closed.
        assert mock_export.call_args.args[3] == {"t1", "t2"}
        assert len(opened_manifests) == 2
        assert open_before_results_read == []

    def test_export_all_experiments__ctrl_c_before_results_read__manifests_closed(
        self, tmp_path, opened_manifests
    ):
        def ctrl_c(futures):
            raise KeyboardInterrupt

        with pytest.raises(KeyboardInterrupt):
            self._export_all(tmp_path, as_completed=ctrl_c)

        # Leaving the executor waits for the exports already submitted.
        assert len(opened_manifests) == 2
        for manifest in opened_manifests:
            _assert_closed(manifest)
