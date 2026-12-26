import pathlib
import sys
import threading
import types
from types import SimpleNamespace
from unittest import mock

import pytest

from opik.message_processing import messages
from opik.integrations.huggingface import hf_bucket_processor


class FakeBucketApi:
    instances = []

    def __init__(self, token=None):
        self.token = token
        self.calls = []
        self.error = None
        self.sync_started = None
        self.sync_release = None
        self.__class__.instances.append(self)

    def sync_bucket(self, source, destination, ignore_existing=False):
        self.calls.append((source, destination, ignore_existing))
        if self.sync_started is not None:
            self.sync_started.set()
            self.sync_release.wait(timeout=2)
        if self.error is not None:
            raise self.error


@pytest.fixture
def exporter_modules(monkeypatch):
    FakeBucketApi.instances = []
    parquet_files = []
    pyarrow = types.ModuleType("pyarrow")
    pyarrow.Table = SimpleNamespace(from_pylist=lambda rows: list(rows))
    parquet = types.ModuleType("pyarrow.parquet")

    def write_table(table, path, compression):
        pathlib.Path(path).write_bytes(repr((table, compression)).encode())
        parquet_files.append((pathlib.Path(path), table, compression))

    parquet.write_table = write_table
    pyarrow.parquet = parquet
    huggingface_hub = types.ModuleType("huggingface_hub")
    huggingface_hub.HfApi = FakeBucketApi
    monkeypatch.setitem(sys.modules, "pyarrow", pyarrow)
    monkeypatch.setitem(sys.modules, "pyarrow.parquet", parquet)
    monkeypatch.setitem(sys.modules, "huggingface_hub", huggingface_hub)
    return parquet_files


@pytest.fixture
def exporter(exporter_modules, tmp_path):
    instance = hf_bucket_processor.HFBucketMessageProcessor(
        bucket_uri="hf://buckets/org/opik-observability",
        token="hf-test-token",
        staging_dir=str(tmp_path / "staging"),
        sync_interval_seconds=3600,
    )
    yield instance
    instance.close(flush=False)


def _batch_message(message_type, items):
    message = message_type(batch=[])
    message.batch = items
    return message


@pytest.mark.parametrize(
    "message_type, expected_directory",
    [
        (messages.CreateTraceBatchMessage, "traces"),
        (messages.CreateSpansBatchMessage, "spans"),
        (messages.AddTraceFeedbackScoresBatchMessage, "feedback"),
        (messages.AddSpanFeedbackScoresBatchMessage, "feedback"),
    ],
)
def test_process__supported_batch__writes_partitioned_parquet(
    exporter, message_type, expected_directory
):
    item = SimpleNamespace(
        as_payload_dict=lambda: {
            "id": "record-1",
            "start_time": "2026-12-23T12:00:00+00:00",
        }
    )

    exporter.process(_batch_message(message_type, [item]))

    files = list(exporter._staging_dir.rglob("*.parquet"))
    assert len(files) == 1
    assert files[0].is_relative_to(exporter._staging_dir / expected_directory)
    assert "year=2026/month=12/day=23" in files[0].as_posix()


def test_process__unrelated_message__does_not_write_file(exporter):
    exporter.process(messages.BaseMessage())

    assert list(exporter._staging_dir.rglob("*.parquet")) == []


@pytest.mark.parametrize(
    "message_type, expected_directory",
    [
        (messages.CreateTraceMessage, "traces"),
        (messages.CreateSpanMessage, "spans"),
    ],
)
def test_process__unbatched_trace_or_span__writes_parquet(
    exporter, message_type, expected_directory
):
    message = object.__new__(message_type)
    message.__dict__.update({"id": "record-1", "input": {"query": "example"}})

    exporter.process(message)

    files = list(exporter._staging_dir.rglob("*.parquet"))
    assert len(files) == 1
    assert files[0].is_relative_to(exporter._staging_dir / expected_directory)


def test_constructor__same_staging_root__isolates_bucket_processors(
    exporter_modules, tmp_path
):
    staging_root = tmp_path / "shared-staging"
    first = hf_bucket_processor.HFBucketMessageProcessor(
        bucket_uri="hf://buckets/org/first",
        staging_dir=str(staging_root),
        sync_interval_seconds=3600,
    )
    second = hf_bucket_processor.HFBucketMessageProcessor(
        bucket_uri="hf://buckets/org/second",
        staging_dir=str(staging_root),
        sync_interval_seconds=3600,
    )

    try:
        assert first._staging_dir != second._staging_dir
        assert first._staging_dir.is_relative_to(staging_root)
        assert second._staging_dir.is_relative_to(staging_root)
    finally:
        first.close(flush=False)
        second.close(flush=False)


def test_flush__new_processor__does_not_upload_another_owner_files(
    exporter_modules, tmp_path
):
    staging_root = tmp_path / "shared-staging"
    previous = hf_bucket_processor.HFBucketMessageProcessor(
        bucket_uri="hf://buckets/org/shared",
        staging_dir=str(staging_root),
        sync_interval_seconds=3600,
    )
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "stale-trace"})
    previous.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    old_files = list(previous._staging_dir.rglob("*.parquet"))
    previous.close(flush=False)

    current = hf_bucket_processor.HFBucketMessageProcessor(
        bucket_uri="hf://buckets/org/shared",
        staging_dir=str(staging_root),
        sync_interval_seconds=3600,
    )
    try:
        assert current._staging_dir != previous._staging_dir
        assert current.flush()
        assert all(file_path.exists() for file_path in old_files)
        api = FakeBucketApi.instances[-1]
        assert api.calls == []
    finally:
        current.close(flush=False)


def test_process__repeated_batches__uses_distinct_filenames(exporter):
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "same-record"})
    message = _batch_message(messages.CreateTraceBatchMessage, [item])

    exporter.process(message)
    exporter.process(message)

    files = list(exporter._staging_dir.rglob("*.parquet"))
    assert len(files) == 2
    assert files[0].name != files[1].name


def test_process__batch_spans_dates__writes_one_file_per_utc_date(exporter):
    items = [
        SimpleNamespace(
            as_payload_dict=lambda: {
                "id": "trace-before-midnight",
                "start_time": "2026-12-23T23:30:00+02:00",
            }
        ),
        SimpleNamespace(
            as_payload_dict=lambda: {
                "id": "trace-after-midnight",
                "start_time": "2026-12-24T02:00:00+00:00",
            }
        ),
    ]

    exporter.process(_batch_message(messages.CreateTraceBatchMessage, items))

    files = list(exporter._staging_dir.rglob("*.parquet"))
    assert len(files) == 2
    paths = {path.as_posix() for path in files}
    assert any("year=2026/month=12/day=23" in path for path in paths)
    assert any("year=2026/month=12/day=24" in path for path in paths)


def test_process__mixed_nested_values__normalizes_for_parquet(
    exporter, exporter_modules
):
    items = [
        SimpleNamespace(
            as_payload_dict=lambda: {
                "input": {"value": [1, "two"]},
                "metadata": 1,
            }
        ),
        SimpleNamespace(
            as_payload_dict=lambda: {
                "input": ["different", {"shape": "value"}],
                "metadata": "two",
            }
        ),
    ]

    exporter.process(_batch_message(messages.CreateTraceBatchMessage, items))

    written_rows = exporter_modules[-1][1]
    assert all(isinstance(row["input"], str) for row in written_rows)
    assert [row["metadata"] for row in written_rows] == ["1", "two"]


def test_flush__sync_succeeds__removes_staged_files(exporter):
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "trace-1"})
    exporter.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    staged_files = list(exporter._staging_dir.rglob("*.parquet"))

    assert exporter.flush()

    api = FakeBucketApi.instances[-1]
    assert api.calls == [
        (str(exporter._staging_dir), "hf://buckets/org/opik-observability", True)
    ]
    assert all(not file_path.exists() for file_path in staged_files)


def test_flush__sync_fails__keeps_files_for_retry(exporter):
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "trace-1"})
    exporter.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    api = FakeBucketApi.instances[-1]
    api.error = RuntimeError("upload failed")

    with mock.patch.object(hf_bucket_processor.LOGGER, "warning"):
        assert not exporter.flush()
    assert len(list(exporter._staging_dir.rglob("*.parquet"))) == 1

    api.error = None
    assert exporter.flush()
    assert list(exporter._staging_dir.rglob("*.parquet")) == []
    assert len(api.calls) == 2


def test_sync_staged__ignores_other_owner_and_removes_temporary_files(exporter):
    foreign_dir = exporter._bucket_staging_root / "another-owner"
    foreign_dir.mkdir()
    (foreign_dir / "foreign.parquet").write_bytes(b"foreign")
    temporary_path = exporter._staging_dir / "traces" / "unfinished.parquet.tmp"
    temporary_path.parent.mkdir(parents=True)
    temporary_path.write_bytes(b"partial")

    assert exporter._sync_staged()

    assert temporary_path.exists() is False
    assert (foreign_dir / "foreign.parquet").exists()
    assert FakeBucketApi.instances[-1].calls == []


def test_sync_staged__missing_staging_root_is_empty_and_worker_survives(exporter):
    exporter._bucket_staging_root.rename(
        exporter._bucket_staging_root.with_name("gone")
    )

    assert exporter._sync_staged()
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "after-removal"})
    exporter.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    assert exporter.flush(timeout=1)


def test_flush__other_processor_syncs_while_failing_processor_keeps_files(
    exporter_modules, tmp_path
):
    root = tmp_path / "shared"
    failing = hf_bucket_processor.HFBucketMessageProcessor(
        "hf://buckets/org/shared", staging_dir=str(root), sync_interval_seconds=3600
    )
    succeeding = hf_bucket_processor.HFBucketMessageProcessor(
        "hf://buckets/org/shared", staging_dir=str(root), sync_interval_seconds=3600
    )
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "trace"})
    failing.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    succeeding.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    failing_api, succeeding_api = FakeBucketApi.instances[-2:]
    failing_api.error = RuntimeError("upload failed")
    try:
        with mock.patch.object(hf_bucket_processor.LOGGER, "warning"):
            assert not failing.flush()
        assert failing.flush() is False
        assert succeeding.flush()
        assert len(list(failing._staging_dir.rglob("*.parquet"))) == 1
        assert list(succeeding._staging_dir.rglob("*.parquet")) == []
    finally:
        failing.close(flush=False)
        succeeding.close(flush=False)


def test_flush__timeout_expires__returns_without_waiting_for_sync(exporter):
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "trace-1"})
    exporter.process(_batch_message(messages.CreateTraceBatchMessage, [item]))
    api = FakeBucketApi.instances[-1]
    api.sync_started = threading.Event()
    api.sync_release = threading.Event()

    assert not exporter.flush(timeout=0.01)
    assert api.sync_started.wait(timeout=1)
    assert list(exporter._staging_dir.rglob("*.parquet"))

    api.sync_release.set()
    exporter.close(flush=False)
    assert list(exporter._staging_dir.rglob("*.parquet")) == []


def test_constructor__invalid_bucket_uri__raises_value_error(
    exporter_modules, tmp_path
):
    with pytest.raises(ValueError, match="hf://buckets/"):
        hf_bucket_processor.HFBucketMessageProcessor(
            bucket_uri="https://huggingface.co/buckets/org/name",
            staging_dir=str(tmp_path),
        )


def test_close__stops_sync_worker(exporter):
    worker = exporter._worker

    exporter.close(flush=False)

    assert not worker.is_alive()
