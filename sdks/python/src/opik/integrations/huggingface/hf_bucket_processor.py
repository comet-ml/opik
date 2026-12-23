from __future__ import annotations

import datetime
import hashlib
import json
import logging
import pathlib
import threading
import time
import uuid
from typing import Any, Dict, List, Optional

from opik import config as opik_config
from opik.message_processing import messages
from opik.message_processing.processors.message_processors import BaseMessageProcessor

LOGGER = logging.getLogger(__name__)


class HFBucketMessageProcessor(BaseMessageProcessor):
    """Exports message batches as immutable Parquet files to an HF Bucket."""

    def __init__(
        self,
        bucket_uri: str,
        token: Optional[str] = None,
        staging_dir: Optional[str] = opik_config.HF_BUCKET_STAGING_DIR_DEFAULT,
        sync_interval_seconds: float = (
            opik_config.HF_BUCKET_SYNC_INTERVAL_SECONDS_DEFAULT
        ),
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
        staging_root = pathlib.Path(
            staging_dir or opik_config.HF_BUCKET_STAGING_DIR_DEFAULT
        ).expanduser()
        bucket_key = hashlib.sha256(self._bucket_uri.encode()).hexdigest()[:16]
        self._bucket_staging_root = staging_root / bucket_key
        self._staging_dir = self._bucket_staging_root / uuid.uuid4().hex
        self._staging_dir.mkdir(parents=True, exist_ok=True)
        self._interval = sync_interval_seconds
        self._lock = threading.RLock()
        self._stop = threading.Event()
        self._sync_requested = threading.Event()
        self._sync_condition = threading.Condition()
        self._requested_sync_id = 0
        self._completed_sync_id = 0
        self._sync_results: Dict[int, bool] = {}
        self._worker = threading.Thread(
            target=self._sync_loop, name="OpikHFBucketSync", daemon=True
        )
        self._worker.start()

    def is_active(self) -> bool:
        return True

    def process(self, message: messages.BaseMessage) -> None:
        if isinstance(
            message,
            (messages.CreateTraceBatchMessage, messages.CreateTraceMessage),
        ):
            category = "traces"
            items = (
                message.batch
                if isinstance(message, messages.CreateTraceBatchMessage)
                else [message]
            )
        elif isinstance(
            message,
            (messages.CreateSpansBatchMessage, messages.CreateSpanMessage),
        ):
            category = "spans"
            items = (
                message.batch
                if isinstance(message, messages.CreateSpansBatchMessage)
                else [message]
            )
        elif isinstance(
            message,
            (
                messages.AddTraceFeedbackScoresBatchMessage,
                messages.AddSpanFeedbackScoresBatchMessage,
            ),
        ):
            category = "feedback"
            items = message.batch
        else:
            return

        rows: List[Dict[str, Any]] = []
        for item in items:
            row = (
                item.model_dump(mode="json")
                if hasattr(item, "model_dump")
                else item.as_payload_dict()
            )
            row["record_type"] = type(message).__name__
            rows.append(row)
        if rows:
            self._write_rows(category, rows)

    @staticmethod
    def _normalize_rows(rows: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        """Convert nested and inconsistent values to stable Arrow column types."""
        keys = {key for row in rows for key in row}
        normalized = [dict(row) for row in rows]
        for key in keys:
            values = [row.get(key) for row in rows if row.get(key) is not None]
            if not values:
                continue
            has_nested = any(isinstance(value, (dict, list, tuple)) for value in values)
            value_types = {type(value) for value in values}
            numeric_types = value_types.issubset({int, float})
            if has_nested or (len(value_types) > 1 and not numeric_types):
                for row in normalized:
                    value = row.get(key)
                    if value is not None:
                        row[key] = json.dumps(value, sort_keys=True, default=str)
            elif numeric_types and float in value_types:
                for row in normalized:
                    if row.get(key) is not None:
                        row[key] = float(row[key])
        return normalized

    def _write_rows(self, category: str, rows: List[Dict[str, Any]]) -> None:
        now = datetime.datetime.now(datetime.timezone.utc)
        rows_by_date: Dict[datetime.date, List[Dict[str, Any]]] = {}
        for row in rows:
            partition_date = self._row_partition_date(row, now)
            rows_by_date.setdefault(partition_date, []).append(row)

        for partition_date, partition_rows in rows_by_date.items():
            self._write_partition(category, partition_date, partition_rows, now)

    @staticmethod
    def _row_partition_date(
        row: Dict[str, Any], fallback: datetime.datetime
    ) -> datetime.date:
        raw_timestamp = row.get("start_time") or row.get("created_at")
        if isinstance(raw_timestamp, datetime.datetime):
            timestamp = raw_timestamp
        elif isinstance(raw_timestamp, str):
            try:
                timestamp = datetime.datetime.fromisoformat(
                    raw_timestamp.replace("Z", "+00:00")
                )
            except ValueError:
                return fallback.date()
        else:
            return fallback.date()

        if timestamp.tzinfo is None:
            timestamp = timestamp.replace(tzinfo=datetime.timezone.utc)
        return timestamp.astimezone(datetime.timezone.utc).date()

    def _write_partition(
        self,
        category: str,
        partition_date: datetime.date,
        rows: List[Dict[str, Any]],
        now: datetime.datetime,
    ) -> None:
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
            table = self._pa.Table.from_pylist(self._normalize_rows(rows))
            self._pq.write_table(table, temporary_path, compression="zstd")
            temporary_path.replace(final_path)

    def flush(self, timeout: Optional[float] = None) -> bool:
        """Request a sync and wait no longer than the caller's time budget."""
        files = list(self._staging_dir.rglob("*.parquet"))
        if not files:
            return True
        with self._sync_condition:
            self._requested_sync_id += 1
            sync_id = self._requested_sync_id
            self._sync_requested.set()
            completed = self._sync_condition.wait_for(
                lambda: self._completed_sync_id >= sync_id,
                timeout=timeout,
            )
            if not completed:
                LOGGER.warning(
                    "Hugging Face Bucket flush timed out; staged files remain available for sync"
                )
                return False
            return self._sync_results.pop(sync_id, False)

    def close(self, timeout: Optional[float] = None, flush: bool = True) -> bool:
        deadline = None if timeout is None else time.monotonic() + timeout
        result = self.flush(timeout) if flush else False
        self._stop.set()
        self._sync_requested.set()
        if deadline is None:
            join_timeout = None if flush else 0.1
        else:
            join_timeout = max(0.0, deadline - time.monotonic())
        self._worker.join(join_timeout)
        return result

    def _sync_loop(self) -> None:
        while not self._stop.is_set():
            requested = self._sync_requested.wait(self._interval)
            if self._stop.is_set():
                break
            if requested:
                self._sync_requested.clear()
            with self._sync_condition:
                sync_id = self._requested_sync_id
            try:
                result = self._sync_staged()
            except Exception:
                result = False
                LOGGER.warning(
                    "Failed to sync staged Opik data to Hugging Face Bucket",
                    exc_info=True,
                )
            if sync_id:
                with self._sync_condition:
                    self._completed_sync_id = max(self._completed_sync_id, sync_id)
                    self._sync_results[sync_id] = result
                    self._sync_condition.notify_all()

    def _sync_staged(self) -> bool:
        owner_dir = self._staging_dir
        try:
            files = list(owner_dir.rglob("*.parquet"))
            for temporary_path in owner_dir.rglob("*.parquet.tmp"):
                temporary_path.unlink(missing_ok=True)
            if not files:
                return True
            with self._lock:
                self._api.sync_bucket(
                    str(owner_dir),
                    self._bucket_uri,
                    ignore_existing=True,
                )
                for file_path in files:
                    file_path.unlink(missing_ok=True)
            return True
        except FileNotFoundError:
            return True
        except Exception:
            LOGGER.warning(
                "Failed to sync staged Opik data to Hugging Face Bucket",
                exc_info=True,
            )
            return False
