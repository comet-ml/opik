"""Unit tests for ExportManifest SQLite transaction atomicity and batching."""

import sqlite3
from pathlib import Path

import pytest

from opik.cli.export_manifest import ExportManifest


class TestExportManifestTransactionAtomicity:
    """Verify multi-statement and batched export manifest writes run in explicit transactions."""

    def test_flush__mid_batch_error__rolls_back_all_rows_and_keeps_pending_buffer(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            trace_ids = {f"trace-{i}" for i in range(5)}
            for trace_id in trace_ids:
                manifest.mark_trace_downloaded(trace_id)

            manifest._conn.execute(
                """
                CREATE TEMP TRIGGER fail_third_trace
                BEFORE INSERT ON downloaded_traces
                WHEN (SELECT COUNT(*) FROM downloaded_traces) >= 2
                BEGIN
                    SELECT RAISE(ABORT, 'simulated mid-batch failure');
                END;
                """
            )

            with pytest.raises(sqlite3.IntegrityError, match="simulated mid-batch"):
                manifest.save()

            assert (
                manifest._conn.execute(
                    "SELECT COUNT(*) FROM downloaded_traces"
                ).fetchone()[0]
                == 0
            )
            assert manifest._pending_downloaded == trace_ids

            # Once the failure clears, retrying save commits all buffered rows.
            manifest._conn.execute("DROP TRIGGER fail_third_trace")
            manifest.save()
            assert manifest.load_downloaded_set() == trace_ids
        finally:
            manifest.close()

    def test_flush__multiple_buffered_traces__executes_in_single_transaction(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            for i in range(5):
                manifest.mark_trace_downloaded(f"trace-{i}")

            traced_sql: list[str] = []
            manifest._conn.set_trace_callback(traced_sql.append)
            try:
                manifest.save()
            finally:
                manifest._conn.set_trace_callback(None)

            normalized = [stmt.strip().upper() for stmt in traced_sql]
            assert normalized.count("BEGIN") == 1
            assert normalized.count("COMMIT") == 1
            assert manifest.downloaded_count() == 5
        finally:
            manifest.close()

    def test_complete__mid_write_error__rolls_back_status_and_timestamps(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            manifest.start("json")
            manifest._conn.execute(
                """
                CREATE TEMP TRIGGER fail_last_exported_at
                BEFORE INSERT ON status
                WHEN NEW.key = 'last_exported_at'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated complete failure');
                END;
                """
            )

            with pytest.raises(
                sqlite3.IntegrityError, match="simulated complete failure"
            ):
                manifest.complete("2026-01-01T00:00:00+00:00")

            assert manifest.status == "in_progress"
            assert manifest.get_last_exported_at() is None
            assert (
                manifest._conn.execute(
                    "SELECT COUNT(*) FROM status WHERE key = 'completed_at'"
                ).fetchone()[0]
                == 0
            )
        finally:
            manifest.close()

    def test_start__mid_write_error__rolls_back_status_and_started_at(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            manifest._conn.execute(
                """
                CREATE TEMP TRIGGER fail_format
                BEFORE INSERT ON status
                WHEN NEW.key = 'format'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated start failure');
                END;
                """
            )

            with pytest.raises(sqlite3.IntegrityError, match="simulated start failure"):
                manifest.start("csv")

            assert manifest.status == "not_started"
            assert manifest.get_format() is None
            assert (
                manifest._conn.execute(
                    "SELECT COUNT(*) FROM status WHERE key = 'started_at'"
                ).fetchone()[0]
                == 0
            )
        finally:
            manifest.close()

    def test_reset__mid_reset_error__rolls_back_status_and_keeps_pending_buffer(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            manifest.start("json")
            manifest.mark_trace_downloaded("trace-persisted")
            manifest.complete("2026-01-01T00:00:00+00:00")
            manifest.mark_trace_downloaded("trace-buffered")

            manifest._conn.execute(
                """
                CREATE TEMP TRIGGER fail_reset_traces
                BEFORE DELETE ON downloaded_traces
                BEGIN
                    SELECT RAISE(ABORT, 'simulated reset failure');
                END;
                """
            )

            with pytest.raises(sqlite3.IntegrityError, match="simulated reset failure"):
                manifest.reset()

            assert manifest.status == "completed"
            assert manifest.get_last_exported_at() == "2026-01-01T00:00:00+00:00"
            assert (
                manifest._conn.execute(
                    "SELECT COUNT(*) FROM downloaded_traces"
                ).fetchone()[0]
                == 1
            )
            assert manifest._pending_downloaded == {"trace-buffered"}
        finally:
            manifest.close()

    def test_flush__sqlite_auto_rollback__preserves_error_and_connection(
        self, tmp_path: Path
    ) -> None:
        manifest = ExportManifest(tmp_path, batch_size=100)
        try:
            manifest.mark_trace_downloaded("trace-1")
            manifest.mark_trace_downloaded("trace-2")

            manifest._conn.execute(
                """
                CREATE TEMP TRIGGER fail_with_rollback
                BEFORE INSERT ON downloaded_traces
                WHEN (SELECT COUNT(*) FROM downloaded_traces) >= 1
                BEGIN
                    SELECT RAISE(ROLLBACK, 'simulated auto-rollback failure');
                END;
                """
            )

            with pytest.raises(
                sqlite3.IntegrityError, match="simulated auto-rollback failure"
            ):
                manifest.save()

            assert not manifest._conn.in_transaction
            assert (
                manifest._conn.execute(
                    "SELECT COUNT(*) FROM downloaded_traces"
                ).fetchone()[0]
                == 0
            )
            manifest._conn.execute("DROP TRIGGER fail_with_rollback")
            manifest.save()
            assert manifest.load_downloaded_set() == {"trace-1", "trace-2"}
        finally:
            manifest.close()
