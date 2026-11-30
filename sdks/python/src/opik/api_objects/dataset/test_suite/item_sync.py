"""Plans the changes that make a test suite match a list of items, and reads
that list from a JSON or YAML file."""

import collections
import dataclasses
import json
import os
import pathlib
from typing import Any, Dict, List, Optional, Tuple, Union

from opik import json_helpers
from . import converters, types as suite_types
from .. import execution_policy

SYNC_FILE_KEYS = {"items", "global_assertions", "global_execution_policy"}


@dataclasses.dataclass
class SyncPlan:
    added: List[suite_types.TestSuiteItem]
    edited: List[Tuple[str, suite_types.TestSuiteItem]]
    deleted_ids: List[str]

    def is_empty(self) -> bool:
        return not (self.added or self.edited or self.deleted_ids)

    def description(self) -> str:
        return (
            f"Synced via SDK: {len(self.added)} added, "
            f"{len(self.edited)} updated, {len(self.deleted_ids)} deleted"
        )


@dataclasses.dataclass
class SyncFile:
    items: List[suite_types.TestSuiteItem]
    global_assertions: Optional[List[str]]
    global_execution_policy: Optional[execution_policy.ExecutionPolicy]


def plan_sync(
    existing_items: List[suite_types.TestSuiteItem],
    items: List[suite_types.TestSuiteItem],
) -> SyncPlan:
    existing_by_data: Dict[bytes, List[suite_types.TestSuiteItem]] = (
        collections.defaultdict(list)
    )
    for existing in existing_items:
        existing_by_data[_data_key(existing["data"])].append(existing)

    added: List[suite_types.TestSuiteItem] = []
    edited: List[Tuple[str, suite_types.TestSuiteItem]] = []
    for item in items:
        matches = existing_by_data[_data_key(item["data"])]
        if not matches:
            added.append(item)
            continue
        existing = matches.pop(0)
        if _settings(item) != _settings(existing):
            edited.append((existing["id"], item))

    deleted_ids = [
        existing["id"]
        for unmatched in existing_by_data.values()
        for existing in unmatched
    ]
    return SyncPlan(added=added, edited=edited, deleted_ids=deleted_ids)


def edit_payload(item_id: str, item: suite_types.TestSuiteItem) -> Dict[str, Any]:
    dataset_item = converters.suite_item_dict_to_dataset_item(item)
    payload: Dict[str, Any] = {
        "id": item_id,
        "description": dataset_item.description,
        "evaluators": [e.model_dump() for e in dataset_item.evaluators or []],
    }
    if dataset_item.execution_policy is None:
        payload["clear_execution_policy"] = True
    else:
        payload["execution_policy"] = dataset_item.execution_policy.model_dump()
    return payload


def read_sync_file(path: Union[str, os.PathLike]) -> SyncFile:
    file_path = pathlib.Path(path)
    content = _parse(file_path)
    if not isinstance(content, dict) or "items" not in content:
        raise ValueError(
            f"{file_path} must contain a mapping with an 'items' list of test "
            "suite items."
        )
    unknown_keys = set(content) - SYNC_FILE_KEYS
    if unknown_keys:
        raise ValueError(
            f"{file_path} has unknown keys {sorted(unknown_keys)}. "
            f"Allowed keys: {sorted(SYNC_FILE_KEYS)}."
        )
    return SyncFile(
        items=content["items"],
        global_assertions=content.get("global_assertions"),
        global_execution_policy=content.get("global_execution_policy"),
    )


def _parse(file_path: pathlib.Path) -> Any:
    text = file_path.read_text()
    if file_path.suffix.lower() not in (".yaml", ".yml"):
        return json.loads(text)
    try:
        import yaml
    except ImportError as error:
        raise ImportError(
            "Syncing a test suite from a YAML file needs pyyaml. "
            "Install it with `pip install pyyaml`, or use a JSON file."
        ) from error
    return yaml.safe_load(text)


def _data_key(data: Dict[str, Any]) -> bytes:
    return json_helpers.dumps(data, default=None, sort_keys=True)


def _settings(item: suite_types.TestSuiteItem) -> Dict[str, Any]:
    policy = item.get("execution_policy")
    return {
        "assertions": list(item.get("assertions") or []),
        "description": item.get("description"),
        "execution_policy": {
            "runs_per_item": policy.get("runs_per_item") or 1,
            "pass_threshold": policy.get("pass_threshold") or 1,
        }
        if policy
        else None,
    }
