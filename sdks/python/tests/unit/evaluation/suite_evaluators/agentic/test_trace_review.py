import json
from types import SimpleNamespace
from unittest import mock

import pytest

from opik.evaluation.suite_evaluators.agentic import review

MODULE = "opik.evaluation.suite_evaluators.agentic.review"


def _trace_context():
    return SimpleNamespace(trace=object(), spans=[], parent_by_child={})


def _findings(*items):
    return json.dumps(
        {
            "findings": [
                {
                    "assertion": a,
                    "passed": p,
                    "reason": r,
                    "confidence": 0.8,
                }
                for a, p, r in items
            ]
        }
    )


@pytest.fixture
def reviewer():
    """Build a judge with the model and the overview sizer stubbed out."""

    def build(**kwargs):
        with mock.patch(f"{MODULE}.models_factory.get", return_value=mock.MagicMock()):
            return review.TraceReviewJudge(track=False, **kwargs)

    return build


@pytest.fixture
def overview():
    with mock.patch(
        "opik.evaluation.suite_evaluators.agentic.compression.span_tree_serializer"
        ".pick_overview_io_char_limit",
        return_value=SimpleNamespace(
            overview=[{"name": "lookup_order"}], has_truncations=False
        ),
    ) as patched:
        yield patched


def test_findings_become_assertion_results_labelled_generated(reviewer, overview):
    judge = reviewer()
    content = _findings(
        (
            "The agent used the order lookup result for the status",
            True,
            "lookup_order returned shipped",
        ),
        ("The agent said the order was delivered", False, "lookup_order says shipped"),
    )

    with mock.patch(f"{MODULE}.loop.run_agentic_judge", return_value=content):
        results = judge.score(
            input="where is my order",
            output="delivered",
            trace_tool_context=_trace_context(),
        )

    assert [r.name for r in results] == [
        "The agent used the order lookup result for the status",
        "The agent said the order was delivered",
    ]
    assert [r.value for r in results] == [True, False]
    assert all(r.category_name == "suite_assertion" for r in results)
    assert all(r.metadata["source"] == "generated" for r in results)
    assert all(r.scoring_failed is False for r in results)


def test_reviewer_gets_the_findings_schema_and_the_verdict_tool(reviewer, overview):
    judge = reviewer()

    with mock.patch(
        f"{MODULE}.loop.run_agentic_judge", return_value=_findings(("a", True, "ok"))
    ) as run:
        judge.score(input="q", output="a", trace_tool_context=_trace_context())

    kwargs = run.call_args.kwargs
    assert kwargs["response_format"] is review.ReviewFindings
    assert kwargs["verdict_description"] == review.REVIEW_VERDICT_DESCRIPTION
    assert kwargs["ctx"] is not None


def test_no_trace_context_fails_without_calling_the_agent(reviewer):
    judge = reviewer()

    with mock.patch(f"{MODULE}.loop.run_agentic_judge") as run:
        results = judge.score(input="q", output="a")

    run.assert_not_called()
    assert len(results) == 1
    assert results[0].scoring_failed is True
    assert "trace context" in results[0].reason


def test_existing_assertions_are_excluded_and_listed_for_the_reviewer(
    reviewer, overview
):
    judge = reviewer(existing_assertions=["Already checked"], max_findings=5)
    content = _findings(
        ("Already checked", True, "dup"),
        ("New finding", True, "ok"),
    )

    with mock.patch(f"{MODULE}.loop.run_agentic_judge", return_value=content) as run:
        results = judge.score(
            input="q", output="a", trace_tool_context=_trace_context()
        )

    assert [r.name for r in results] == ["New finding"]
    assert "- Already checked" in run.call_args.kwargs["user_prompt"]


def test_duplicates_are_dropped_and_the_cap_is_applied(reviewer, overview):
    judge = reviewer(max_findings=2)
    content = _findings(
        ("one", True, "a"),
        ("one", True, "a again"),
        ("two", False, "b"),
        ("three", True, "c"),
    )

    with mock.patch(f"{MODULE}.loop.run_agentic_judge", return_value=content):
        results = judge.score(
            input="q", output="a", trace_tool_context=_trace_context()
        )

    assert [r.name for r in results] == ["one", "two"]


def test_invalid_findings_become_a_failed_score(reviewer, overview):
    judge = reviewer()

    with mock.patch(f"{MODULE}.loop.run_agentic_judge", return_value="not json"):
        results = judge.score(
            input="q", output="a", trace_tool_context=_trace_context()
        )

    assert len(results) == 1
    assert results[0].name == review.REVIEW_NAME
    assert results[0].scoring_failed is True


def test_empty_reviewer_response_becomes_a_failed_score(reviewer, overview):
    judge = reviewer()

    with mock.patch(f"{MODULE}.loop.run_agentic_judge", return_value=""):
        results = judge.score(
            input="q", output="a", trace_tool_context=_trace_context()
        )

    assert results[0].scoring_failed is True


def test_max_findings_must_be_positive(reviewer):
    with pytest.raises(ValueError):
        reviewer(max_findings=0)
