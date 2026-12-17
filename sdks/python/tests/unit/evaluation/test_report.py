import pytest

from opik.evaluation import report, test_case, test_result
from opik.evaluation.metrics import score_result

# The vertical border rich draws around the summary panel.
PANEL_BORDER = chr(0x2502)


@pytest.fixture(autouse=True)
def wide_console(monkeypatch):
    # rich wraps at the terminal width; keep each summary line on one line.
    monkeypatch.setenv("COLUMNS", "200")


def _test_results():
    return [
        test_result.TestResult(
            test_case=test_case.TestCase(
                trace_id="trace-1", dataset_item_id="item-1", task_output={}
            ),
            score_results=[score_result.ScoreResult(name="equals_metric", value=1.0)],
            trial_id=1,
        )
    ]


def _summary_lines(capsys, experiment_scores):
    report.display_experiment_results(
        dataset_name="the-dataset",
        total_time=1.0,
        test_results=_test_results(),
        experiment_scores=experiment_scores,
    )
    return [
        line.strip(PANEL_BORDER + " ") for line in capsys.readouterr().out.splitlines()
    ]


def test_display_experiment_results__failed_experiment_score_with_reason__reason_shown_under_it(
    capsys,
):
    lines = _summary_lines(
        capsys,
        [
            score_result.ScoreResult(
                name="coverage",
                value=0.0,
                scoring_failed=True,
                reason="needs at least 10 test results, got 1",
            )
        ],
    )

    failed_line = lines.index("coverage: failed")
    assert lines[failed_line + 1] == "needs at least 10 test results, got 1"


def test_display_experiment_results__multiline_reason__every_line_shown(capsys):
    lines = _summary_lines(
        capsys,
        [
            score_result.ScoreResult(
                name="coverage",
                value=0.0,
                scoring_failed=True,
                reason="first line\nsecond line",
            )
        ],
    )

    failed_line = lines.index("coverage: failed")
    assert lines[failed_line + 1 : failed_line + 3] == ["first line", "second line"]


def test_display_experiment_results__reason_with_square_brackets__printed_as_is(
    capsys,
):
    lines = _summary_lines(
        capsys,
        [
            score_result.ScoreResult(
                name="coverage",
                value=0.0,
                scoring_failed=True,
                reason="[bold]not markup[/bold]",
            )
        ],
    )

    assert "[bold]not markup[/bold]" in lines


@pytest.mark.parametrize("reason", [None, ""])
def test_display_experiment_results__failed_experiment_score_without_reason__only_failed_shown(
    capsys, reason
):
    lines = _summary_lines(
        capsys,
        [
            score_result.ScoreResult(
                name="coverage", value=0.0, scoring_failed=True, reason=reason
            ),
            score_result.ScoreResult(name="accuracy", value=0.5),
        ],
    )

    failed_line = lines.index("coverage: failed")
    assert lines[failed_line + 1] == "accuracy: 0.5000"


def test_display_experiment_results__successful_experiment_score__reason_not_shown(
    capsys,
):
    lines = _summary_lines(
        capsys,
        [score_result.ScoreResult(name="accuracy", value=0.5, reason="all good")],
    )

    assert "accuracy: 0.5000" in lines
    assert "all good" not in lines
