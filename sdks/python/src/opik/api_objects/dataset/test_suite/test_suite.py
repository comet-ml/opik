"""
Test Suite API for regression testing LLM applications.

Test Suites are pre-configured regression test suites that let you
validate that prompt changes, model updates, or code modifications don't
break existing functionality.
"""

from __future__ import annotations

import logging
import os
from typing import Any, Callable, Dict, List, Optional, Tuple, Union, TYPE_CHECKING

if TYPE_CHECKING:
    import pandas as pd

    from opik.api_objects import opik_client as opik_client_module
    from opik.evaluation.suite_evaluators.llm_judge import LLMJudge

import datetime

from opik import exceptions as opik_exceptions
from opik.api_objects.prompt import base_prompt
from opik.api_objects.dataset import dataset
from opik.api_objects.experiment import experiment_item
from opik.rest_api.types import dataset_version_public
from . import types as suite_types, converters, item_sync
from .. import validators, execution_policy, rest_operations


LOGGER = logging.getLogger(__name__)

LLMTask = Callable[[Dict[str, Any]], Any]


def _evaluators_equal(a: List[LLMJudge], b: List[LLMJudge]) -> bool:
    """Compare two lists of LLMJudge evaluators by their assertion sets."""
    a_assertions = sorted(assertion for e in a for assertion in e.assertions)
    b_assertions = sorted(assertion for e in b for assertion in e.assertions)
    return a_assertions == b_assertions


def validate_task_result(
    result: Any,
    input_data: Any = None,
) -> Dict[str, Any]:
    """Normalise the value returned by a task function into a result dict.

    If *result* is already a :class:`dict`, it is returned as-is (the
    supported keys are ``"input"`` and ``"output"``).

    For any other type the value is wrapped automatically::

        {"output": result}

    When *input_data* is also provided the wrapper becomes::

        {"input": input_data, "output": result}

    Args:
        result: Value returned by the task callable.
        input_data: Optional input that was passed to the task. Included in
            the wrapper dict as ``"input"`` when *result* is not a dict.

    Returns:
        A dict suitable for use as an experiment trace result.
    """
    if isinstance(result, dict):
        missing = {"input", "output"} - result.keys()
        if missing:
            raise ValueError(
                f"The task function must return a dict with 'input' and "
                f"'output' keys, but the returned dict is missing: "
                f"{missing}. Got keys: {set(result.keys())}. "
                f"Example: return {{'input': data, 'output': response}}"
            )
        return result

    wrapped: Dict[str, Any] = {"output": result}
    if input_data is not None:
        wrapped["input"] = input_data
    return wrapped


class TestSuiteVersion:
    """
    A read-only view of a specific test suite version.

    Provides access to suite items, assertions, and execution policy at a
    specific version point in time. Does not allow mutations.

    Obtain an instance via :meth:`TestSuite.get_version_view`.
    """

    def __init__(
        self,
        name: str,
        dataset_version: dataset.DatasetVersion,
        version_info: dataset_version_public.DatasetVersionPublic,
    ) -> None:
        self._name = name
        self._dataset_version = dataset_version
        self._version_info = version_info

    @property
    def name(self) -> str:
        """The name of the test suite this version belongs to."""
        return self._name

    @property
    def id(self) -> str:
        """The dataset ID of the test suite."""
        return self._dataset_version.dataset_id

    @property
    def version_name(self) -> Optional[str]:
        """The sequential version name (e.g., 'v1', 'v2')."""
        return self._version_info.version_name

    @property
    def version_id(self) -> Optional[str]:
        """The unique identifier of this specific version."""
        return self._version_info.id

    @property
    def is_latest(self) -> Optional[bool]:
        """Whether this is the latest version."""
        return self._version_info.is_latest

    @property
    def items_total(self) -> Optional[int]:
        """Total number of items in this version."""
        return self._version_info.items_total

    @property
    def version_hash(self) -> Optional[str]:
        """The unique hash identifier of this version."""
        return self._version_info.version_hash

    @property
    def tags(self) -> Optional[List[str]]:
        """Tags associated with this version."""
        return self._version_info.tags

    @property
    def items_added(self) -> Optional[int]:
        """Number of items added since the previous version."""
        return self._version_info.items_added

    @property
    def items_modified(self) -> Optional[int]:
        """Number of items modified since the previous version."""
        return self._version_info.items_modified

    @property
    def items_deleted(self) -> Optional[int]:
        """Number of items deleted since the previous version."""
        return self._version_info.items_deleted

    @property
    def change_description(self) -> Optional[str]:
        """Description of changes in this version."""
        return self._version_info.change_description

    @property
    def created_at(self) -> Optional[datetime.datetime]:
        """Timestamp when this version was created."""
        return self._version_info.created_at

    @property
    def created_by(self) -> Optional[str]:
        """User who created this version."""
        return self._version_info.created_by

    @property
    def project_name(self) -> Optional[str]:
        """The project name associated with the test suite."""
        return self._dataset_version.project_name

    @property
    def __internal_api__dataset_version__(self) -> dataset.DatasetVersion:
        """Internal access to the underlying dataset version. Not part of the public API."""
        return self._dataset_version

    def get_items(
        self,
        nb_samples: Optional[int] = None,
        filter_string: Optional[str] = None,
    ) -> List[suite_types.TestSuiteItem]:
        """
        Retrieve suite items at this version as a list of dictionaries.

        Args:
            nb_samples: Maximum number of items to retrieve.
            filter_string: Optional OQL filter string.

        Returns:
            A list of item dicts with keys: id, data, description,
            assertions, execution_policy.
        """
        return [
            converters.dataset_item_to_suite_item_dict(item)
            for item in self._dataset_version.__internal_api__stream_items_as_dataclasses__(
                nb_samples=nb_samples,
                filter_string=filter_string,
            )
        ]

    def get_global_assertions(self) -> List[str]:
        """
        Get the suite-level assertions stored in this version.

        Returns:
            List of assertion strings.
        """
        return converters.version_evaluators_to_assertions(
            self._version_info.evaluators
        )

    def get_global_execution_policy(self) -> execution_policy.ExecutionPolicy:
        """
        Get the suite-level execution policy stored in this version.

        Returns:
            ExecutionPolicy dict with runs_per_item and pass_threshold.
        """
        return converters.version_policy_to_execution_policy(
            self._version_info.execution_policy
        )


class TestSuite:
    """
    A pre-configured regression test suite for LLM applications.

    Test Suites let you:
    - Define test cases with inputs and context
    - Configure assertions that will be checked by an LLM
    - Run tests against any task function

    Suite-level assertions and execution policy are stored in the dataset's
    metadata and read by the evaluation engine when running the suite.

    Example:
        >>> import opik
        >>>
        >>> client = opik.Opik()
        >>>
        >>> suite = client.create_test_suite(
        ...     name="Refund Policy Tests",
        ...     description="Regression tests for refund scenarios",
        ...     global_assertions=[
        ...         "Response does not contain hallucinated information",
        ...         "Response is helpful to the user",
        ...     ],
        ... )
        >>>
        >>> suite.insert([
        ...     {
        ...         "data": {"user_input": "How do I get a refund?", "user_tier": "premium"},
        ...         "assertions": ["Response is polite"],
        ...     },
        ... ])
        >>>
        >>> results = opik.run_tests(test_suite=suite, task=my_llm_function)
    """

    def __init__(
        self,
        name: str,
        dataset_: dataset.Dataset,
        client: Optional["opik_client_module.Opik"] = None,
    ):
        """
        Internal constructor — not part of the public API.

        Use :meth:`opik.Opik.create_test_suite` or
        :meth:`opik.Opik.get_or_create_test_suite` instead.
        """
        self._name = name
        self._dataset = dataset_
        self._client = client

    @property
    def id(self) -> str:
        """The ID of the test suite."""
        return self._dataset.id

    @property
    def name(self) -> str:
        """The name of the test suite."""
        return self._name

    @property
    def description(self) -> Optional[str]:
        """The description of the test suite."""
        return self._dataset.description

    @property
    def project_name(self) -> Optional[str]:
        """The project name associated with the test suite."""
        return self._dataset.project_name

    @property
    def __internal_api__dataset__(self) -> dataset.Dataset:
        """Internal access to the underlying dataset. Not part of the public API."""
        return self._dataset

    @property
    def items_count(self) -> Optional[int]:
        """The total number of items in the test suite."""
        return self._dataset.dataset_items_count

    def get_tags(self) -> List[str]:
        """
        Get the tags for the suite.

        Returns:
            List of tag strings.
        """
        return self._dataset.get_tags()

    def get_item_experiment_results(
        self,
        item_id: str,
        dataset_versions: Optional[List[str]] = None,
        max_results: int = 1000,
    ) -> List[experiment_item.ExperimentItemContent]:
        """
        Returns one item's results across every experiment run on this suite.

        Use it to see how a single test case scored over time. Each result is one
        experiment's run of the item, with its ``experiment_id``, feedback scores,
        assertion results, output and trace. Results span every version of the item
        unless ``dataset_versions`` narrows them.

        Args:
            item_id: The test suite item's id. Must be a UUID.
            dataset_versions: Test suite version hashes or tags. Only experiments run
                against one of these versions are included. Defaults to every version.
            max_results: The maximum number of results to return.

        Returns:
            List[ExperimentItemContent]: The item's results, one per run: an
            experiment with ``runs_per_item`` above 1 contributes several.
            Optimizer trial, mini-batch and mutation experiments are excluded.

        Raises:
            ValueError: If ``item_id`` is not a UUID.
            DatasetVersionNotFound: If a version in ``dataset_versions`` does not exist.

        Note:
            For several items at once, such as every item with a tag, use
            ``Opik.get_experiments_client().find_experiment_items_for_dataset`` with
            the suite's name and a ``filter_string`` such as
            ``'tags contains "team-x"'``.
        """
        return self._dataset.get_item_experiment_results(
            item_id=item_id,
            dataset_versions=dataset_versions,
            max_results=max_results,
        )

    def get_current_version_name(self) -> Optional[str]:
        """
        Get the current version name of the test suite.

        Returns:
            The current version name (e.g., 'v1', 'v2'), or None if
            no version exists.
        """
        return self._dataset.get_current_version_name()

    def get_version_info(
        self,
    ) -> Optional[dataset_version_public.DatasetVersionPublic]:
        """
        Get version information for the current (latest) version.

        Returns:
            DatasetVersionPublic containing the current version's metadata,
            or None if no version exists yet.
        """
        return self._dataset.get_version_info()

    def get_version_view(self, version_name: str) -> TestSuiteVersion:
        """
        Get a read-only view of a specific version.

        Args:
            version_name: The version name (e.g., 'v1', 'v2').

        Returns:
            A read-only TestSuiteVersion for accessing the specified
            version's items, assertions, and execution policy.

        Raises:
            opik.exceptions.DatasetVersionNotFound: If the version does not
                exist.
        """
        version_info = rest_operations.find_version_by_name(
            rest_client=self._dataset._rest_client,
            dataset_id=self._dataset.id,
            version_name=version_name,
        )
        if version_info is None:
            raise opik_exceptions.DatasetVersionNotFound(
                f"Version '{version_name}' not found in test suite '{self._name}'"
            )

        dataset_version = dataset.DatasetVersion(
            dataset_name=self._name,
            dataset_id=self._dataset.id,
            rest_client=self._dataset._rest_client,
            version_info=version_info,
            project_name=self._dataset.project_name,
            client=self._dataset.client,
        )
        return TestSuiteVersion(
            name=self._name,
            dataset_version=dataset_version,
            version_info=version_info,
        )

    def get_items(
        self,
        nb_samples: Optional[int] = None,
        filter_string: Optional[str] = None,
    ) -> List[suite_types.TestSuiteItem]:
        """
        Retrieve suite items as a list of dictionaries.

        Each item dict has keys: ``id``, ``data``, ``description``,
        ``assertions``, ``execution_policy``.

        Args:
            nb_samples: Maximum number of items to retrieve.
                If None, all items are returned.
            filter_string: Optional OQL filter string to filter items.

        Returns:
            A list of item dictionaries.

        Note:
            To look at a test suite's items without writing code, AI coding assistants
            connected to the Opik MCP server can call
            ``list("dataset_item", dataset_id=...)``.
            See https://www.comet.com/docs/opik/mcp-server
        """
        return [
            converters.dataset_item_to_suite_item_dict(item)
            for item in self._dataset.__internal_api__stream_items_as_dataclasses__(
                nb_samples=nb_samples,
                filter_string=filter_string,
            )
        ]

    def to_pandas(self) -> "pd.DataFrame":
        """
        Convert the test suite items to a pandas DataFrame.

        Requires the ``pandas`` library to be installed.

        Returns:
            A pandas DataFrame containing all items with columns
            such as ``id``, ``data``, ``assertions``, ``description``,
            and ``execution_policy``.
        """
        return converters.to_pandas(self.get_items())

    def to_json(self) -> str:
        """
        Convert the test suite items to a JSON string.

        Returns:
            A JSON string representation of all items.
        """
        return converters.to_json(self.get_items())

    def insert_from_json(
        self,
        json_array: str,
        keys_mapping: Optional[Dict[str, str]] = None,
        ignore_keys: Optional[List[str]] = None,
        deduplication: bool = True,
    ) -> None:
        """
        Insert test suite items from a JSON string.

        Each JSON object must map to valid test suite item keys after
        applying ``keys_mapping``:

        - ``data`` (required) — dict of test case inputs
        - ``assertions`` — list of assertion strings
        - ``description`` — item description
        - ``execution_policy`` — dict with ``runs_per_item`` and ``pass_threshold``
        - ``id`` — item identifier (auto-generated if omitted)

        Args:
            json_array: JSON string of format ``[{...}, {...}]``.
            keys_mapping: Maps JSON keys to the target keys listed above.
                Example: ``{"test_data": "data", "checks": "assertions"}``
            ignore_keys: Keys in the JSON dicts to skip during import.
            deduplication: Whether to skip items whose content already exists in
                the suite. See :meth:`insert` for details.
        """
        keys_mapping = {} if keys_mapping is None else keys_mapping
        ignore_keys = [] if ignore_keys is None else ignore_keys

        self.insert(
            converters.from_json(json_array, keys_mapping, ignore_keys),
            deduplication=deduplication,
        )

    def insert_from_pandas(
        self,
        dataframe: "pd.DataFrame",
        keys_mapping: Optional[Dict[str, str]] = None,
        ignore_keys: Optional[List[str]] = None,
        deduplication: bool = True,
    ) -> None:
        """
        Insert test suite items from a pandas DataFrame.

        Requires the ``pandas`` library to be installed.

        Each DataFrame row must map to valid test suite item keys after
        applying ``keys_mapping``:

        - ``data`` (required) — dict of test case inputs
        - ``assertions`` — list of assertion strings
        - ``description`` — item description
        - ``execution_policy`` — dict with ``runs_per_item`` and ``pass_threshold``
        - ``id`` — item identifier (auto-generated if omitted)

        Args:
            dataframe: pandas DataFrame.
            keys_mapping: Maps column names to the target keys listed above.
                Example: ``{"test_data": "data", "checks": "assertions"}``
            ignore_keys: Column names in the DataFrame to skip during import.
            deduplication: Whether to skip items whose content already exists in
                the suite. See :meth:`insert` for details.
        """
        keys_mapping = {} if keys_mapping is None else keys_mapping
        ignore_keys = [] if ignore_keys is None else ignore_keys

        self.insert(
            converters.from_pandas(dataframe, keys_mapping, ignore_keys),
            deduplication=deduplication,
        )

    def insert_from_jsonl_file(
        self,
        file_path: str,
        keys_mapping: Optional[Dict[str, str]] = None,
        ignore_keys: Optional[List[str]] = None,
        deduplication: bool = True,
    ) -> None:
        """
        Read JSONL from a file and insert items into the test suite.

        Each line must be a JSON object that maps to valid test suite item
        keys after applying ``keys_mapping``:

        - ``data`` (required) — dict of test case inputs
        - ``assertions`` — list of assertion strings
        - ``description`` — item description
        - ``execution_policy`` — dict with ``runs_per_item`` and ``pass_threshold``
        - ``id`` — item identifier (auto-generated if omitted)

        Args:
            file_path: Path to the JSONL file.
            keys_mapping: Maps JSON keys to the target keys listed above.
                Example: ``{"test_data": "data", "checks": "assertions"}``
            ignore_keys: Keys in the JSON objects to skip during import.
            deduplication: Whether to skip items whose content already exists in
                the suite. See :meth:`insert` for details.
        """
        keys_mapping = {} if keys_mapping is None else keys_mapping
        ignore_keys = [] if ignore_keys is None else ignore_keys

        self.insert(
            converters.from_jsonl_file(file_path, keys_mapping, ignore_keys),
            deduplication=deduplication,
        )

    def update_test_settings(
        self,
        *,
        global_execution_policy: Optional[execution_policy.ExecutionPolicy] = None,
        global_assertions: Optional[List[str]] = None,
    ) -> None:
        """
        Update the suite-level assertions and/or execution policy.

        Supports partial updates: any parameter not provided will retain
        its current value. If the new values are identical to the current
        values, no new version is created.

        Args:
            global_execution_policy: New execution policy for the suite.
                If not provided, the current policy is kept.
            global_assertions: New suite-level assertions. Each string
                describes an expected behavior that will be checked by an
                LLM. If not provided, the current assertions are kept.

        Raises:
            ValueError: If nothing to update is provided.
        """
        if global_execution_policy is not None:
            validators.validate_execution_policy(global_execution_policy)

        resolved = validators.resolve_evaluators(
            global_assertions, None, "suite-level assertions"
        )

        if resolved is None and global_execution_policy is None:
            raise ValueError(
                "At least one of 'global_assertions' or "
                "'global_execution_policy' must be provided."
            )

        version_info = self._dataset.get_version_info()

        if version_info is None:
            new_evaluators = resolved or []
            new_policy = (
                global_execution_policy
                or execution_policy.DEFAULT_EXECUTION_POLICY.copy()
            )
            rest_operations.create_initial_test_suite_version(
                rest_client=self._dataset._rest_client,
                dataset_id=self._dataset.id,
                evaluators=new_evaluators,
                exec_policy=new_policy,
            )
            return

        current_evaluators = self._dataset.get_evaluators()
        current_policy = self.get_global_execution_policy()

        new_evaluators = resolved if resolved is not None else current_evaluators
        new_policy = (
            global_execution_policy
            if global_execution_policy is not None
            else current_policy
        )

        if (
            _evaluators_equal(new_evaluators, current_evaluators)
            and new_policy == current_policy
        ):
            return

        change_parts: List[str] = []
        if resolved is not None:
            change_parts.append("assertions")
        if global_execution_policy is not None:
            change_parts.append("execution policy")

        rest_operations.update_test_suite_dataset(
            rest_client=self._dataset._rest_client,
            dataset_id=self._dataset.id,
            base_version_id=version_info.id,
            evaluators=new_evaluators,
            exec_policy=new_policy,
            change_description=f"Updated {' and '.join(change_parts)} via SDK",
        )

    def delete(self, items_ids: List[str]) -> None:
        """
        Delete items from the test suite by their IDs.

        Args:
            items_ids: List of item IDs to delete.
        """
        self._dataset.delete(items_ids)

    def clear(self) -> None:
        """
        Delete all items from the test suite.
        """
        item_ids = [
            item.id
            for item in self._dataset.__internal_api__stream_items_as_dataclasses__()
            if item.id is not None
        ]
        if item_ids:
            self._dataset.delete(item_ids)

    def get_global_execution_policy(self) -> execution_policy.ExecutionPolicy:
        """
        Get the suite-level execution policy.

        Returns:
            ExecutionPolicy dict with runs_per_item and pass_threshold.
        """
        return self._dataset.get_execution_policy()

    def get_global_assertions(self) -> List[str]:
        """
        Get the suite-level assertions.

        Returns:
            List of assertion strings.
        """
        return converters.evaluators_to_assertions(self._dataset.get_evaluators())

    def update(
        self,
        items: List[suite_types.TestSuiteItem],
        deduplication: bool = True,
    ) -> None:
        """
        Update existing items in the test suite.

        Each item dict must include an ``"id"`` key identifying the item to
        update.  The remaining keys (``"data"``, ``"assertions"``,
        ``"description"``, ``"execution_policy"``) replace the previous values.

        Args:
            items: List of item dicts to update. Each must contain ``"id"``.
            deduplication: Whether to skip items whose content already exists in
                the suite. See :meth:`insert` for details.

        Raises:
            DatasetItemUpdateOperationRequiresItemId: If any item is missing
                an ``"id"`` key.
        """
        for item in items:
            if not str(item.get("id") or "").strip():
                # covers a missing id as well as None / whitespace-only ids,
                # which SkipValidation would otherwise carry into the request
                raise opik_exceptions.DatasetItemUpdateOperationRequiresItemId(
                    f"Missing id for test suite item to update: {item}"
                )

        self.insert(items, deduplication=deduplication)

    def insert(
        self,
        items: List[suite_types.TestSuiteItem],
        deduplication: bool = True,
    ) -> None:
        """
        Insert test cases into the test suite.

        Args:
            items: List of test case items to add.
            deduplication: Whether to skip items whose content already exists
                in the suite. Pass ``False`` to insert every item as-is
                without any duplicate checking, which is significantly faster
                on large suites.

        Example:
            >>> suite.insert([
            ...     {"data": {"question": "How do I get a refund?"}},
            ...     {
            ...         "data": {"question": "Is my account hacked?"},
            ...         "assertions": ["Response treats the concern with urgency"],
            ...         "execution_policy": {"runs_per_item": 5, "pass_threshold": 4},
            ...     },
            ... ])
        """
        validators.validate_suite_items(items)

        ds_items = [converters.suite_item_dict_to_dataset_item(item) for item in items]
        self._dataset.__internal_api__insert_items_as_dataclasses__(
            ds_items, deduplication=deduplication
        )

    def sync(
        self,
        items: Union[List[suite_types.TestSuiteItem], str, os.PathLike],
        *,
        global_assertions: Optional[List[str]] = None,
        global_execution_policy: Optional[execution_policy.ExecutionPolicy] = None,
    ) -> None:
        """
        Make the test suite match ``items``, in one new version.

        Items are matched on their ``data``:

        - Same ``data``: the item keeps its id, so its experiment history
          continues. Its assertions, execution policy and description are
          updated when they changed.
        - New or changed ``data``: a new item is created.
        - Suite items whose ``data`` is not in ``items`` are deleted.

        The suite-level assertions and execution policy are updated in the same
        version when they are given. No version is created when nothing
        changed, so it is safe to call on every run, for example to sync test
        cases kept in a file next to the agent code.

        Args:
            items: The full list of test cases, or the path to a JSON or YAML
                file (YAML needs ``pyyaml``). The file has the same item shape
                as :meth:`insert`, under an ``items`` key, and can set
                ``global_assertions`` and ``global_execution_policy``::

                    global_assertions:
                      - The agent is polite.
                    items:
                      - description: A refund request
                        data: {question: How do I get a refund?}
                        assertions: [The agent explains the refund policy.]

            global_assertions: New suite-level assertions. Not allowed with a
                file, which sets them itself.
            global_execution_policy: New suite-level execution policy. Not
                allowed with a file, which sets it itself.
        """
        if isinstance(items, (str, os.PathLike)):
            if global_assertions is not None or global_execution_policy is not None:
                raise ValueError(
                    "Set global_assertions and global_execution_policy in the "
                    "file when sync gets a file path."
                )
            sync_file = item_sync.read_sync_file(items)
            items = sync_file.items
            global_assertions = sync_file.global_assertions
            global_execution_policy = sync_file.global_execution_policy

        validators.validate_suite_items(items)
        if global_execution_policy is not None:
            validators.validate_execution_policy(global_execution_policy)
        evaluators = validators.resolve_evaluators(
            global_assertions, None, "suite-level assertions"
        )

        evaluators, global_execution_policy = self._changed_settings(
            evaluators, global_execution_policy
        )
        plan = item_sync.plan_sync(self.get_items(), items)
        if plan.is_empty() and evaluators is None and global_execution_policy is None:
            return

        version_info = (
            self._dataset.get_version_info()
            or rest_operations.create_initial_test_suite_version(
                rest_client=self._dataset._rest_client,
                dataset_id=self._dataset.id,
                evaluators=evaluators or [],
                exec_policy=global_execution_policy
                or execution_policy.DEFAULT_EXECUTION_POLICY.copy(),
            )
        )

        rest_operations.apply_test_suite_item_changes(
            rest_client=self._dataset._rest_client,
            dataset_id=self._dataset.id,
            base_version_id=version_info.id,
            added_items=[
                self._dataset._item_payload(
                    converters.suite_item_dict_to_dataset_item(item)
                )
                for item in plan.added
            ],
            edited_items=[
                item_sync.edit_payload(item_id, item) for item_id, item in plan.edited
            ],
            deleted_ids=plan.deleted_ids,
            change_description=plan.description(),
            evaluators=evaluators,
            exec_policy=global_execution_policy,
        )
        self._dataset.__internal_api__hashes_synced__ = False

    def _changed_settings(
        self,
        evaluators: Optional[List[LLMJudge]],
        policy: Optional[execution_policy.ExecutionPolicy],
    ) -> Tuple[Optional[List[LLMJudge]], Optional[execution_policy.ExecutionPolicy]]:
        if evaluators is not None and _evaluators_equal(
            evaluators, self._dataset.get_evaluators()
        ):
            evaluators = None
        if policy == self.get_global_execution_policy():
            policy = None
        return evaluators, policy

    def __internal_api__run_optimization_suite__(
        self,
        task: LLMTask,
        *,
        experiment_name_prefix: Optional[str] = None,
        experiment_name: Optional[str] = None,
        project_name: Optional[str] = None,
        experiment_config: Optional[Dict[str, Any]] = None,
        prompts: Optional[List[base_prompt.BasePrompt]] = None,
        experiment_tags: Optional[List[str]] = None,
        verbose: int = 2,
        worker_threads: int = 16,
        model: Optional[str] = None,
        optimization_id: Optional[str] = None,
        experiment_type: Optional[str] = None,
        dataset_item_ids: Optional[List[str]] = None,
        dataset_filter_string: Optional[str] = None,
        client: Optional["opik_client_module.Opik"] = None,
        generate_report: bool = True,
        report_output_path: Optional[str] = None,
        blueprint_id: Optional[str] = None,
    ) -> suite_types.TestSuiteResult:
        """
        Internal entry point used by the optimizer framework.
        """
        from opik.evaluation.evaluator import __internal_api__run_test_suite__

        return __internal_api__run_test_suite__(
            suite_dataset=self._dataset,
            task=task,
            client=client,
            dataset_item_ids=dataset_item_ids,
            dataset_filter_string=dataset_filter_string,
            experiment_name_prefix=experiment_name_prefix,
            experiment_name=experiment_name,
            project_name=project_name,
            experiment_config=experiment_config,
            prompts=prompts,
            experiment_tags=experiment_tags,
            verbose=verbose,
            task_threads=worker_threads,
            evaluator_model=model,
            optimization_id=optimization_id,
            experiment_type=experiment_type,
            generate_report=generate_report,
            report_output_path=report_output_path,
            blueprint_id=blueprint_id,
        )
