from __future__ import annotations

import datetime
import logging
import pathlib
import threading
import uuid
from typing import Any, Dict, List, Optional

from opik.message_processing import messages
from opik.message_processing.processors.message_processors import BaseMessageProcessor

LOGGER = logging.getLogger(__name__)


class HFBucketMessageProcessor(BaseMessageProcessor):
    """Exports message batches as immutable Parquet files to an HF Bucket."""

    def __init__(
        self,
        bucket_uri: str,
        token: Optional[str] = None,
        staging_dir: Optional[str] = None,
        sync_interval_seconds: float = 30.0,
    ) -> None:
        if not bucket_uri.startswith("hf://buckets/"):
            raise ValueError("hf_bucket_uri must start with 'hf://buckets/'")
        if sync_interval_seconds <= 0:
            raise ValueError("sync_interval_seconds must be greater than zero")
        try:
            import pyarrow as pa
            import pyarrow.parquet as pq
            from huggingface_hub import HfApi
        except ImportError as ex:
            raise ImportError(
                "HF Bucket export requires the optional dependencies. "
                "Install with `pip install 'opik[hf]'`."
            ) from ex

        self._pa = pa
        self._pq = pq
        self._api = HfApi(token=token)
        self._bucket_uri = bucket_uri.rstrip("/")
        self._staging_dir = pathlib.Path(
            staging_dir or pathlib.Path.home() / ".opik" / "hf-export"
        ).expanduser()
        self._staging_dir.mkdir(parents=True, exist_ok=True)
        self._interval = sync_interval_seconds
        self._lock = threading.RLock()
        self._stop = threading.Event()
        self._worker = threading.Thread(
            target=self._sync_loop, name="OpikHFBucketSync", daemon=True
        )
        self._worker.start()

    def is_active(self) -> bool:
        return True

    def process(self, message: messages.BaseMessage) -> None:
        if isinstance(message, messages.CreateTraceBatchMessage):
            category = "traces"
        elif isinstance(message, messages.CreateSpansBatchMessage):
            category = "spans"
        elif isinstance(
            message,
            (
                messages.AddTraceFeedbackScoresBatchMessage,
                messages.AddSpanFeedbackScoresBatchMessage,
            ),
        ):
            category = "feedback"
        else:
            return

        rows: List[Dict[str, Any]] = []
        for item in message.batch:
            row = (
                item.model_dump(mode="json")
                if hasattr(item, "model_dump")
                else item.as_payload_dict()
            )
            row["record_type"] = type(message).__name__
            rows.append(row)
        if rows:
            self._write_rows(category, rows)

    def _write_rows(self, category: str, rows: List[Dict[str, Any]]) -> None:
        now = datetime.datetime.now(datetime.timezone.utc)
        partition_date = now.date()
        if rows:
            raw_timestamp = rows[0].get("start_time") or rows[0].get("created_at")
            if isinstance(raw_timestamp, str):
                try:
                    partition_date = datetime.datetime.fromisoformat(
                        raw_timestamp.replace("Z", "+00:00")
                    ).date()
                except ValueError:
                    pass
        folder = (
            self._staging_dir
            / category
            / f"year={partition_date:%Y}"
            / f"month={partition_date:%m}"
            / f"day={partition_date:%d}"
        )
        folder.mkdir(parents=True, exist_ok=True)
        filename = f"part-{now:%Y%m%dT%H%M%S.%fZ}-{uuid.uuid4().hex}.parquet"
        final_path = folder / filename
        temporary_path = folder / f".{filename}.tmp"
        with self._lock:
            table = self._pa.Table.from_pylist(rows)
            self._pq.write_table(table, temporary_path, compression="zstd")
            temporary_path.replace(final_path)

    def flush(self, timeout: Optional[float] = None) -> bool:
        """Synchronize currently staged files once."""
        del timeout  # sync_bucket is synchronous and does not accept a timeout.
        files = list(self._staging_dir.rglob("*.parquet"))
        if not files:
            return True
        try:
            with self._lock:
                self._api.sync_bucket(
                    str(self._staging_dir),
                    self._bucket_uri,
                    ignore_existing=True,
                )
                for file_path in files:
                    file_path.unlink(missing_ok=True)
            return True
        except Exception:
            LOGGER.warning(
                "Failed to sync staged Opik data to Hugging Face Bucket",
                exc_info=True,
            )
            return False

    def close(self, timeout: Optional[float] = None, flush: bool = True) -> bool:
        result = self.flush(timeout) if flush else False
        self._stop.set()
        join_timeout = timeout if timeout is not None else (None if flush else 0.1)
        self._worker.join(join_timeout)
        return result

    def _sync_loop(self) -> None:
        while not self._stop.wait(self._interval):
            self.flush(timeout=0)
