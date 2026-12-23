"""Unit tests for the test suite summary printed to the console."""

from typing import List, Optional

import pytest

from opik.api_objects.dataset.test_suite import suite_result_constructor
from opik.api_objects.dataset.test_suite.report_processors import displayer
from opik.evaluation import evaluation_result, test_case, test_result
from opik.evaluation.metrics import score_result

PASSED = [True]
FAILED = [False]
NO_ASSERTIONS: List[bool] = []


def _suite_result(items: List[List[bool]]):
    """One run per item; each item is the list of its assertion verdicts."""
    test_results = [
        test_result.TestResult(
            test_case=test_case.TestCase(
                trace_id=f"trace-{index}",
                dataset_item_id=f"item-{index}",
                task_output={"input": "question", "output": "answer"},
                dataset_item_content={},
            ),
            score_results=[
                score_result.ScoreResult(name="Is polite", value=verdict)
                for verdict in verdicts
            ],
            trial_id=0,
        )
        for index, verdicts in enumerate(items)
    ]
    return suite_result_constructor.build_suite_result(
        evaluation_result.EvaluationResult(
            experiment_id="experiment-id",
            dataset_id="dataset-id",
            experiment_name="experiment",
            test_results=test_results,
            experiment_url=None,
            trial_count=1,
        ),
        suite_name="suite",
        total_time=1.0,
    )


def _printed_value(output: str, label: str) -> Optional[str]:
    for line in output.splitlines():
        content = line.strip("│ ")
        if content.startswith(label):
            return content[len(label) :].strip()
    return None


@pytest.mark.parametrize(
    "items, items_passed, pass_rate",
    [
        pytest.param(
            [PASSED, FAILED, NO_ASSERTIONS, NO_ASSERTIONS],
            "3/4",
            "50.0% (1/2 items with assertions)",
            id="items-without-assertions-left-out",
        ),
        pytest.param(
            [FAILED, NO_ASSERTIONS],
            "1/2",
            "0.0% (0/1 items with assertions)",
            id="only-checked-item-failed",
        ),
        pytest.param([PASSED, PASSED, FAILED], "2/3", "66.7%", id="all-checked"),
        pytest.param([FAILED], "0/1", "0.0%", id="all-checked-and-failed"),
        pytest.param([NO_ASSERTIONS, NO_ASSERTIONS], "2/2", "N/A", id="none-checked"),
        pytest.param([], "0/0", "N/A", id="no-items"),
    ],
)
def test_display_suite_results__pass_rate__counts_only_items_with_assertions(
    items, items_passed, pass_rate, capsys, monkeypatch
):
    monkeypatch.setenv("COLUMNS", "120")

    displayer.display_suite_results(_suite_result(items), verbose=1, report_path=None)

    output = capsys.readouterr().out
    assert _printed_value(output, "Items passed:") == items_passed
    assert _printed_value(output, "Pass rate:") == pass_rate
