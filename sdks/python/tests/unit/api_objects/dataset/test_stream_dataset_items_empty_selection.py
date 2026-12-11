"""An explicit empty ``dataset_item_ids`` selects nothing without reading the dataset.

Regression for https://github.com/comet-ml/opik/issues/9540: a fresh resume
checkpoint that resolved to zero items used to yield nothing but still page
through every row. The fake transport below mirrors the backend's cursor
pagination so these tests observe the requests as well as the returned items.
"""

import json
from typing import Iterable, List, Optional, Tuple
from unittest.mock import Mock

from opik.api_objects.dataset import rest_operations


def _row(item_id: str) -> bytes:
    return (
        json.dumps({"id": item_id, "source": "sdk", "data": {"q": "?"}}).encode()
        + b"\n"
    )


class _CursorTransport:
    """Serve ``rows where id < last_retrieved_id``, newest first, page-limited."""

    def __init__(self, rows: List[bytes]) -> None:
        self.rows = rows

    def stream(
        self,
        dataset_name: str,
        project_name: Optional[str],
        last_retrieved_id: Optional[str],
        steam_limit: int,
        filters: Optional[str],
        dataset_version: Optional[str],
    ) -> Iterable[bytes]:
        rows = self.rows
        if last_retrieved_id is not None:
            index = next(
                i
                for i, row in enumerate(rows)
                if json.loads(row)["id"] == last_retrieved_id
            )
            rows = rows[index + 1 :]
        return rows[:steam_limit]


def _stream(selection: Optional[List[str]]) -> Tuple[List[str], int]:
    transport = _CursorTransport([_row(f"r{i}") for i in (5, 4, 3, 2, 1)])
    client = Mock()
    client.datasets.stream_dataset_items.side_effect = transport.stream

    items = list(
        rest_operations.stream_dataset_items(
            rest_client=client,
            dataset_name="d",
            project_name=None,
            batch_size=2,
            dataset_item_ids=selection,
        )
    )
    return [item.id for item in items], client.datasets.stream_dataset_items.call_count


def test_stream_dataset_items__empty_selection__yields_nothing():
    # An explicit empty selection must not even ask the backend for a page.
    assert _stream([]) == ([], 0)


def test_stream_dataset_items__none_selection__yields_all_items():
    # ``None`` remains the "no ID filter" signal; the fix must not touch it.
    assert _stream(None)[0] == ["r5", "r4", "r3", "r2", "r1"]


def test_stream_dataset_items__nonempty_selection__yields_requested_subset():
    # A real selection keeps working: only the pinned ids are yielded, across
    # more than one page.
    assert _stream(["r4", "r1"])[0] == ["r4", "r1"]
