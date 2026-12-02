from unittest import mock

from opik.evaluation import rest_operations
from opik.evaluation.metrics import score_result


def _suite_result(name, value, metadata=None):
    return score_result.ScoreResult(
        name=name,
        value=value,
        reason="because",
        category_name=rest_operations.SUITE_ASSERTION_CATEGORY,
        metadata=metadata,
    )


def test_generated_and_user_assertions_are_sent_with_their_own_source():
    client = mock.MagicMock()

    rest_operations.log_test_result_feedback_scores(
        client=client,
        score_results=[
            _suite_result("user assertion", True),
            _suite_result(
                "generated assertion", False, metadata={"source": "generated"}
            ),
        ],
        trace_id="trace-1",
        project_name="proj",
    )

    client.log_assertion_results.assert_called_once()
    sent = client.log_assertion_results.call_args.kwargs["assertion_results"]
    by_name = {item["name"]: item for item in sent}
    assert by_name["user assertion"]["source"] == "sdk"
    assert by_name["user assertion"]["status"] == "passed"
    assert by_name["generated assertion"]["source"] == "generated"
    assert by_name["generated assertion"]["status"] == "failed"


def test_unlabelled_results_default_to_sdk_source():
    assert (
        rest_operations._assertion_source(_suite_result("a", True, metadata=None))
        == "sdk"
    )
    assert (
        rest_operations._assertion_source(
            _suite_result("a", True, metadata={"source": "something-else"})
        )
        == "sdk"
    )
