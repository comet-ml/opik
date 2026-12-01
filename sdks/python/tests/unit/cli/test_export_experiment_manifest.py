"""Unit tests for closing the per-experiment export manifest.

export_experiment_by_id opens an ExportManifest (SQLite, WAL mode) per
experiment, manifest_<id>.db, and returns it to its caller. A sqlite3 connection
is freed only by the cyclic garbage collector, so an unclosed manifest keeps
manifest_<id>.db and its -wal/-shm files open after the export finishes. On
Windows that also locks the export directory.

  export_experiment_by_id
    - closes the manifest itself on its early return and when it raises
    - a failed close is logged; the original error still propagates

  export_experiment_by_name_or_id, export_experiment_by_name and
  _export_all_experiments
    - close every manifest they get back, whatever the outcome
    - no manifest_<id>.db-wal / -shm files are left after the export
    - a failed close is logged; the export still returns its result
"""

import sqlite3
from unittest.mock import MagicMock, patch

import pytest

from opik.api_objects.experiment.experiment_item import ExperimentItemContent
from opik.cli.export_manifest import ExportManifest

_EXPERIMENT_MODULE = "opik.cli.exports.experiment"
_ALL_MODULE = "opik.cli.exports.all"


@pytest.fixture
def opened_manifests():
    """Record each ExportManifest the export opens; close them all at teardown."""
    manifests = []

    def open_manifest(*args, **kwargs):
        manifest = ExportManifest(*args, **kwargs)
        manifests.append(manifest)
        return manifest

    with patch(f"{_EXPERIMENT_MODULE}.ExportManifest", side_effect=open_manifest):
        yield manifests

    for manifest in manifests:
        manifest.close()


def _make_experiment(experiment_id, trace_id):
    experiment = MagicMock()
    experiment.id = experiment_id
    experiment.name = "exp"
    experiment.dataset_name = None
    experiment.get_experiment_data.return_value.prompt_versions = []
    experiment.get_items.return_value = [
        ExperimentItemContent(
            id=f"item-{experiment_id}",
            dataset_item_id=f"dataset-item-{experiment_id}",
            trace_id=trace_id,
            dataset_item_data={},
            evaluation_task_output={},
            feedback_scores=[],
        )
    ]
    return experiment


def _assert_closed(manifest):
    with pytest.raises(sqlite3.ProgrammingError):
        manifest.get_format()


def _patch_close_then_fail():
    real_close = ExportManifest.close

    def close_then_fail(manifest):
        # Release the connection so it does not leak past the test, then fail.
        real_close(manifest)
        raise sqlite3.OperationalError("disk I/O error")

    return patch.object(
        ExportManifest, "close", autospec=True, side_effect=close_then_fail
    )


class TestExportExperimentByIdClosesManifest:
    def test_export_experiment_by_id__experiment_not_found__manifest_closed(
        self, tmp_path, opened_manifests
    ):
        from opik.cli.exports.experiment import export_experiment_by_id

        client = MagicMock()
        client.get_experiment_by_id.return_value = None

        result = export_experiment_by_id(
            client, tmp_path, "proj", "e1", None, False, False, "json"
        )

        assert result == ({"datasets": 0, "prompts": 0, "traces": 0}, 0, None)
        (manifest,) = opened_manifests
        _assert_closed(manifest)

    def test_export_experiment_by_id__get_items_raises__manifest_closed(
        self, tmp_path, opened_manifests
    ):
        from opik.cli.exports.experiment import export_experiment_by_id

        experiment = _make_experiment("e1", "t1")
        experiment.get_items.side_effect = RuntimeError("items fetch failed")
        client = MagicMock()
        client.get_experiment_by_id.return_value = experiment

        with pytest.raises(RuntimeError, match="items fetch failed"):
            export_experiment_by_id(
                client, tmp_path, "proj", "e1", None, False, False, "json"
            )

        (manifest,) = opened_manifests
        _assert_closed(manifest)

    def test_export_experiment_by_id__close_fails__original_error_raised(
        self, tmp_path, opened_manifests
    ):
        from opik.cli.exports.experiment import export_experiment_by_id

        experiment = _make_experiment("e1", "t1")
        experiment.get_items.side_effect = RuntimeError("items fetch failed")
        client = MagicMock()
        client.get_experiment_by_id.return_value = experiment

        with (
            _patch_close_then_fail() as mock_close,
            patch(f"{_EXPERIMENT_MODULE}.LOGGER.warning") as mock_warning,
        ):
            with pytest.raises(RuntimeError, match="items fetch failed"):
                export_experiment_by_id(
                    client, tmp_path, "proj", "e1", None, False, False, "json"
                )

        mock_close.assert_called_once()
        mock_warning.assert_called_once()
        assert mock_warning.call_args.args[0].startswith(
            "Failed to close the export manifest"
        )


class TestExportExperimentByNameOrIdClosesManifest:
    def _export_by_name_or_id(self, tmp_path, **export_traces):
        """Run the ID path with export_traces_by_ids patched by *export_traces*.

        Returns the export_traces_by_ids mock and the sys.exit code (None if the
        export returned normally).
        """
        from opik.cli.exports import experiment as experiment_module

        client = MagicMock()
        client.get_experiment_by_id.return_value = _make_experiment("e1", "t1")

        with (
            patch(f"{_EXPERIMENT_MODULE}.opik.Opik", return_value=client),
            patch(
                f"{_EXPERIMENT_MODULE}.prepare_project_export_dir",
                return_value=("pid", tmp_path),
            ),
            patch(
                f"{_EXPERIMENT_MODULE}.export_traces_by_ids", **export_traces
            ) as mock_export,
        ):
            try:
                experiment_module.export_experiment_by_name_or_id(
                    "e1", "ws", "proj", str(tmp_path), None, None, False, False, "json"
                )
            except SystemExit as e:
                return mock_export, e.code
        return mock_export, None

    @pytest.mark.parametrize(
        "export_traces, expected_exit_code",
        [
            ({"return_value": (1, 0, 0)}, None),
            ({"return_value": (0, 0, 1)}, 1),
            ({"side_effect": RuntimeError("unexpected failure")}, 1),
        ],
        ids=["clean_run", "trace_failure", "exception_during_trace_export"],
    )
    def test_export_experiment_by_name_or_id__any_outcome__manifest_closed(
        self, tmp_path, opened_manifests, export_traces, expected_exit_code
    ):
        mock_export, exit_code = self._export_by_name_or_id(tmp_path, **export_traces)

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
    def _export_by_name(self, tmp_path, experiments, trace_export_outcome):
        """Run the by-name export; return its sys.exit code (None if it returned)."""
        from opik.cli.exports import experiment as experiment_module

        client = MagicMock()
        client.get_experiments_by_name.return_value = experiments

        with (
            patch(f"{_EXPERIMENT_MODULE}.opik.Opik", return_value=client),
            patch(
                f"{_EXPERIMENT_MODULE}.prepare_project_export_dir",
                return_value=("pid", tmp_path),
            ),
            patch(
                f"{_EXPERIMENT_MODULE}.export_collected_trace_ids",
                return_value=trace_export_outcome,
            ),
        ):
            try:
                experiment_module.export_experiment_by_name(
                    "exp", "ws", "proj", str(tmp_path), None, None, False, False, "json"
                )
            except SystemExit as e:
                return e.code
        return None

    def test_export_experiment_by_name__several_experiments__all_manifests_closed(
        self, tmp_path, opened_manifests
    ):
        experiments = [_make_experiment("e1", "t1"), _make_experiment("e2", "t2")]

        exit_code = self._export_by_name(tmp_path, experiments, (2, 0, 0))

        assert exit_code is None
        assert len(opened_manifests) == 2
        for manifest in opened_manifests:
            _assert_closed(manifest)

    def test_export_experiment_by_name__trace_failure__manifest_closed(
        self, tmp_path, opened_manifests
    ):
        experiments = [_make_experiment("e1", "t1")]

        exit_code = self._export_by_name(tmp_path, experiments, (0, 0, 1))

        assert exit_code == 1
        (manifest,) = opened_manifests
        _assert_closed(manifest)

    def test_export_experiment_by_name__second_experiment_fails__all_manifests_closed(
        self, tmp_path, opened_manifests
    ):
        failing = _make_experiment("e2", "t2")
        failing.get_items.side_effect = RuntimeError("items fetch failed")
        experiments = [_make_experiment("e1", "t1"), failing]

        exit_code = self._export_by_name(tmp_path, experiments, (2, 0, 0))

        assert exit_code == 1
        assert len(opened_manifests) == 2
        for manifest in opened_manifests:
            _assert_closed(manifest)


class TestExportAllExperimentsClosesManifests:
    def _export_all(self, tmp_path):
        from opik.cli.exports.all import _export_all_experiments

        experiments = [_make_experiment("e1", "t1"), _make_experiment("e2", "t2")]
        client = MagicMock()
        client.get_experiment_by_id.side_effect = {e.id: e for e in experiments}.get

        with (
            patch(f"{_ALL_MODULE}._paginate_experiments", return_value=experiments),
            patch(
                f"{_ALL_MODULE}.export_collected_trace_ids", return_value=(2, 0, 0)
            ) as mock_export,
        ):
            result = _export_all_experiments(
                client=client,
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

    def test_export_all_experiments__experiments_exported__manifests_closed(
        self, tmp_path, opened_manifests
    ):
        result, mock_export = self._export_all(tmp_path)

        assert result == (2, 0, 2, 0, 0, False)
        # The trace IDs are read from each manifest before it is closed.
        assert mock_export.call_args.args[3] == {"t1", "t2"}
        assert len(opened_manifests) == 2
        for manifest in opened_manifests:
            _assert_closed(manifest)

    def test_export_all_experiments__close_fails__still_returns_result(
        self, tmp_path, opened_manifests
    ):
        with (
            _patch_close_then_fail() as mock_close,
            patch(f"{_EXPERIMENT_MODULE}.LOGGER.warning") as mock_warning,
        ):
            result, _ = self._export_all(tmp_path)

        assert result == (2, 0, 2, 0, 0, False)
        assert mock_close.call_count == 2
        assert mock_warning.call_count == 2
        assert mock_warning.call_args.args[0].startswith(
            "Failed to close the export manifest"
        )
