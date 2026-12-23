import pathlib
import sys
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
        self.__class__.instances.append(self)

    def sync_bucket(self, source, destination, ignore_existing=False):
        self.calls.append((source, destination, ignore_existing))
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


def test_process__repeated_batches__uses_distinct_filenames(exporter):
    item = SimpleNamespace(as_payload_dict=lambda: {"id": "same-record"})
    message = _batch_message(messages.CreateTraceBatchMessage, [item])

    exporter.process(message)
    exporter.process(message)

    files = list(exporter._staging_dir.rglob("*.parquet"))
    assert len(files) == 2
    assert files[0].name != files[1].name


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


def test_constructor__invalid_bucket_uri__raises_value_error(exporter_modules, tmp_path):
    with pytest.raises(ValueError, match="hf://buckets/"):
        hf_bucket_processor.HFBucketMessageProcessor(
            bucket_uri="https://huggingface.co/buckets/org/name",
            staging_dir=str(tmp_path),
        )


def test_close__stops_sync_worker(exporter):
    worker = exporter._worker

    exporter.close(flush=False)

    assert not worker.is_alive()
