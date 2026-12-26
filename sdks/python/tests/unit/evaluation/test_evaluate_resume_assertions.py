"""Resuming an evaluation whose dataset items carry their own assertions.

``evaluate()`` and ``evaluate_resume()`` run for real against the in-memory
backend. Only the judge's verdicts are scripted, and the experiment is a small
stand-in that returns what the first run wrote, in the Compare endpoint's shape.
"""

import json
from types import SimpleNamespace
from typing import Any, Dict, List
from unittest import mock

import pytest

from opik import evaluation, url_helpers
from opik.api_objects import opik_client
from opik.api_objects.dataset import dataset_item
from opik.api_objects.experiment import experiment_item
from opik.evaluation.metrics import base_metric, score_result
from opik.evaluation.models import models_factory
from opik.evaluation.suite_evaluators import llm_judge

ASSERTION = "The reply answers the question"
# By hand: 3 of the 4 replies pass, so the pass rate is 0.75. The only failure
# is in the first half, so a resume that loses that half reports 1.0.
VERDICTS = {"refund": False, "hours": True, "shipping": True, "returns": True}


class _ScriptedJudge:
    supported_features = SimpleNamespace(reasoning_effort=False)

    def generate_chat_completion(self, messages: Any, **_: Any) -> Dict[str, str]:
        topic = next(t for t in VERDICTS if f"reply about {t}" in str(messages))
        verdict = {
            "score": VERDICTS[topic],
            "reason": f"checked {topic}",
            "confidence": 1.0,
        }
        return {"content": json.dumps({"assertion_1": verdict})}


class _ReplyLength(base_metric.BaseMetric):
    def score(self, reply: str, **_: Any) -> score_result.ScoreResult:
        return score_result.ScoreResult(name="reply_length", value=len(reply))


class _StoredExperiment:
    """Keeps the experiment items and serves them back like the backend does."""

    id = "experiment-id"
    name = "experiment-name"
    dataset_name = "support-questions"
    project_name = None
    prompts = None

    def __init__(self, fake_backend: Any) -> None:
        self._fake_backend = fake_backend
        self._references: List[Any] = []
        self.metadata: Dict[str, Any] = {}
        self.feedback_scores: List[Dict[str, Any]] = []
        self.assertion_results: List[Dict[str, Any]] = []
        self.logged_scores: Dict[str, float] = {}

    def insert(self, experiment_items_references: List[Any]) -> None:
        self._references.extend(experiment_items_references)

    def get_experiment_data(self) -> SimpleNamespace:
        return SimpleNamespace(metadata=self.metadata)

    def log_experiment_scores(
        self, score_results: List[score_result.ScoreResult]
    ) -> None:
        self.logged_scores.update({s.name: s.value for s in score_results})

    def get_items(self, **_: Any) -> List[experiment_item.ExperimentItemContent]:
        opik_client.get_global_client().flush()
        outputs = {trace.id: trace.output for trace in self._fake_backend.trace_trees}
        return [
            experiment_item.ExperimentItemContent.from_compare_dict(
                {
                    "id": f"item-of-{reference.trace_id}",
                    "trace_id": reference.trace_id,
                    "dataset_item_id": reference.dataset_item_id,
                    "output": outputs[reference.trace_id],
                    "feedback_scores": [
                        {"name": score["name"], "value": score["value"]}
                        for score in self.feedback_scores
                        if score["id"] == reference.trace_id
                    ],
                    "assertion_results": [
                        {
                            "value": result["name"],
                            "passed": result["status"] == "passed",
                            "reason": result["reason"],
                        }
                        for result in self.assertion_results
                        if result["id"] == reference.trace_id
                    ],
                }
            )
            for reference in self._references
        ]


def _dataset() -> mock.MagicMock:
    def stream(**_: Any) -> Any:
        config = llm_judge.LLMJudge(assertions=[ASSERTION], track=False).to_config()
        evaluator = dataset_item.EvaluatorItem(
            name="llm_judge",
            type="llm_judge",
            config=config.model_dump(by_alias=True, exclude_none=True),
        )
        return iter(
            dataset_item.DatasetItem(id=topic, topic=topic, evaluators=[evaluator])
            for topic in VERDICTS
        )

    dataset = mock.MagicMock()
    dataset.id = "dataset-id"
    dataset.name = "support-questions"
    dataset.project_name = None
    dataset.dataset_items_count = len(VERDICTS)
    dataset.get_version_info.return_value = SimpleNamespace(
        id="version-id", version_name="v1"
    )
    dataset.get_version_view.return_value = dataset
    dataset.get_items.return_value = [{"id": t, "topic": t} for t in VERDICTS]
    dataset.__internal_api__stream_items_as_dataclasses__ = stream
    return dataset


def _reply(item: Dict[str, Any]) -> Dict[str, Any]:
    reply = f"reply about {item['topic']}"
    return {"input": item["topic"], "output": reply, "reply": reply}


def _pass_rate(test_results: List[Any]) -> score_result.ScoreResult:
    verdicts = [
        score.value
        for result in test_results
        for score in result.score_results
        if score.name == ASSERTION
    ]
    return score_result.ScoreResult(
        name="pass_rate", value=sum(verdicts) / len(verdicts)
    )


@pytest.fixture
def stored_experiment(fake_backend):
    stored = _StoredExperiment(fake_backend)

    def create_experiment(*_: Any, experiment_config: Dict[str, Any], **__: Any) -> Any:
        stored.metadata = experiment_config
        return stored

    with (
        mock.patch.object(models_factory, "get", lambda *_, **__: _ScriptedJudge()),
        mock.patch.object(
            url_helpers, "get_experiment_url_by_id", return_value="any_url"
        ),
        mock.patch.multiple(
            opik_client.Opik,
            create_experiment=mock.Mock(side_effect=create_experiment),
            get_experiment_by_id=mock.Mock(return_value=stored),
            get_dataset=mock.Mock(return_value=_dataset()),
            log_traces_feedback_scores=mock.Mock(
                side_effect=lambda scores, **_: stored.feedback_scores.extend(scores)
            ),
            log_assertion_results=mock.Mock(
                side_effect=lambda assertion_results, **_: (
                    stored.assertion_results.extend(assertion_results)
                )
            ),
        ),
    ):
        yield stored


def _scores_by_item(result: Any) -> Dict[str, List[Any]]:
    return {
        test_result.test_case.dataset_item_id: sorted(
            (score.name, score.value, score.reason, score.category_name)
            for score in test_result.score_results
        )
        for test_result in result.test_results
    }


def test_evaluate_resume__items_with_assertions__same_scores_as_uninterrupted_run(
    stored_experiment,
):
    settings: Dict[str, Any] = {
        "scoring_metrics": [_ReplyLength(track=False)],
        "experiment_scoring_functions": [_pass_rate],
        "task_threads": 1,
        "verbose": 0,
    }

    def task_with_outage(item: Dict[str, Any]) -> Dict[str, Any]:
        if item["topic"] in ("shipping", "returns"):
            raise ConnectionError("model is down")
        return _reply(item)

    with pytest.raises(ConnectionError):
        evaluation.evaluate(_dataset(), task_with_outage, **settings)

    resumed_topics: List[str] = []

    def task_after_outage(item: Dict[str, Any]) -> Dict[str, Any]:
        resumed_topics.append(item["topic"])
        return _reply(item)

    resumed = evaluation.evaluate_resume(
        stored_experiment.id, task_after_outage, **settings
    )
    stored_after_resume = dict(stored_experiment.logged_scores)
    uninterrupted = evaluation.evaluate(_dataset(), _reply, **settings)

    assert resumed_topics == ["shipping", "returns"]
    assert _scores_by_item(resumed) == _scores_by_item(uninterrupted)
    statistics = resumed.aggregate_evaluation_scores().aggregated_scores
    assert sorted(statistics[ASSERTION].values) == [0.0, 1.0, 1.0, 1.0]
    assert statistics[ASSERTION].mean == 0.75
    assert len(statistics["reply_length"].values) == 4
    assert stored_after_resume == {"pass_rate": 0.75}
