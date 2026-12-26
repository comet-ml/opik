from __future__ import annotations

import hashlib
import json
import unittest.mock as mock
from collections.abc import Callable

import pytest

from opik_optimizer.utils import dataset
from opik_optimizer.utils.dataset import record_matches_filter_by


def test_record_matches_filter_by_supports_common_predicates() -> None:
    record = {"task_id": "abc", "split": "train", "score": 0.8}

    assert record_matches_filter_by(record, {"task_id": "abc"})
    assert record_matches_filter_by(record, {"split": {"train", "validation"}})
    assert record_matches_filter_by(record, {"score": lambda v: v > 0.5})
    assert not record_matches_filter_by(record, {"task_id": "def"})


def test_load_hf_dataset_slice_appends_filter_suffix(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, str] = {}

    def _fake_fetch_records_for_slice(**_kwargs: object) -> list[dict[str, str]]:
        return [{"id": "1"}, {"id": "2"}]

    def _fake_create_dataset_from_records(
        *,
        dataset_name: str,
        records: list[dict[str, str]],
        expected_size: int,
        test_mode: bool,
        project_name: str | None = None,
    ) -> mock.Mock:
        captured["dataset_name"] = dataset_name
        return mock.Mock(name="dataset")

    monkeypatch.setattr(
        dataset, "fetch_records_for_slice", _fake_fetch_records_for_slice
    )
    monkeypatch.setattr(
        dataset, "create_dataset_from_records", _fake_create_dataset_from_records
    )

    dataset.load_hf_dataset_slice(
        base_name="arc_agi2",
        requested_split="train",
        presets={
            "train": {
                "source_split": "train",
                "start": 0,
                "count": 2,
                "dataset_name": "arc_agi2_train",
            }
        },
        default_source_split="train",
        load_kwargs_resolver=lambda _split: {},
        start=None,
        count=None,
        dataset_name=None,
        test_mode=False,
        seed=42,
        test_mode_count=None,
        prefer_presets=True,
        filter_by={"task_id": "abc"},
    )

    assert captured["dataset_name"].startswith("arc_agi2_train_filtered_")


@pytest.mark.parametrize("membership", [list, tuple, set, frozenset])
def test_membership_filters_use_distinct_cached_datasets(
    monkeypatch: pytest.MonkeyPatch,
    membership: Callable[[list[int | str]], object],
) -> None:
    cache: dict[str, mock.Mock] = {}

    def get_or_create_dataset(name: str, project_name: str | None = None) -> mock.Mock:
        if name not in cache:
            rows: list[dict[str, object]] = []
            cache[name] = mock.Mock()
            cache[name].get_items.side_effect = rows.copy
            cache[name].insert.side_effect = rows.extend
        return cache[name]

    client = mock.Mock()
    client.get_or_create_dataset.side_effect = get_or_create_dataset
    monkeypatch.setattr(
        dataset.opik.api_objects.opik_client, "get_client_cached", lambda: client
    )

    def load(values: list[int | str]) -> list[int]:
        result = dataset.load_hf_dataset_slice(
            base_name="probe",
            requested_split=None,
            presets={},
            default_source_split="train",
            load_kwargs_resolver=lambda _: {},
            custom_loader=lambda *_: [{"x": 1}, {"x": 2}],
            filter_by={"x": membership(values)},
            seed=42,
        )
        return [row["x"] for row in result.get_items()]

    assert load([1, "2"]) == [1]
    assert load(["1", 2]) == [2]
    assert load([1, "2"]) == [1]
    assert len(cache) == 2
    assert all(entry.insert.call_count == 1 for entry in cache.values())


def test_membership_fingerprint_changes_legacy_key_and_sorts_unordered_values() -> None:
    legacy_payload = json.dumps([("x", ["1", "2"])], sort_keys=True)
    legacy_key = hashlib.md5(legacy_payload.encode("utf-8")).hexdigest()[:8]
    # Even a string-only membership might have reused another type's old key.
    assert dataset.filter_by_fingerprint({"x": ["1", "2"]}) != legacy_key
    assert dataset.filter_by_fingerprint({"x": (1, "1")}) == (
        dataset.filter_by_fingerprint({"x": ("1", 1)})
    )
    assert dataset.filter_by_fingerprint({"x": {1, "1"}}) == (
        dataset.filter_by_fingerprint({"x": frozenset({"1", 1})})
    )


def test_membership_fingerprint_accepts_types_without_module() -> None:
    anonymous_int = type("AnonymousInt", (int,), {"__module__": None})
    unusual = anonymous_int(1)
    first = dataset.filter_by_fingerprint({"x": (unusual, "2")})
    assert first == dataset.filter_by_fingerprint({"x": ("2", unusual)})
    assert first == dataset.filter_by_fingerprint({"x": {unusual, "2"}})


def test_membership_fingerprint_ignores_container_order() -> None:
    first = dataset.filter_by_fingerprint({"x": [1, "2"]})
    assert first == dataset.filter_by_fingerprint({"x": ["2", 1]})
    assert first == dataset.filter_by_fingerprint({"x": ("2", 1)})
    assert first == dataset.filter_by_fingerprint({"x": {1, "2"}})
