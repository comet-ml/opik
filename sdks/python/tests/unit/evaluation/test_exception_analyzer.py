import builtins
import sys
from typing import Any, Dict, List

import httpx
import litellm.exceptions
import openai
import pytest

from opik import evaluation
from opik.evaluation.engine import exception_analyzer
from opik.evaluation.engine.metrics_evaluator import _compute_metric_scores
from opik.evaluation.metrics import base_metric, score_result
from opik.evaluation.types import ErrorTolerance

PROVIDER_MODULES = ("openai", "litellm", "litellm.exceptions")


class ErrorWithStatusCode(Exception):
    def __init__(self, status_code: int) -> None:
        super().__init__(f"the provider answered {status_code}")
        self.status_code = status_code


class AlwaysPasses(base_metric.BaseMetric):
    def __init__(self) -> None:
        super().__init__(name="always_passes", track=False)

    def score(self, output: str, **ignored: Any) -> score_result.ScoreResult:
        return score_result.ScoreResult(name=self.name, value=1.0)


class RaisesInScore(base_metric.BaseMetric):
    def __init__(self) -> None:
        super().__init__(name="raises_in_score", track=False)

    def score(self, output: str, **ignored: Any) -> score_result.ScoreResult:
        raise ValueError("judge is unreachable")


def _openai_rate_limit_error() -> openai.RateLimitError:
    request = httpx.Request("POST", "https://api.example.com/v1/chat/completions")
    return openai.RateLimitError(
        "rate limited", response=httpx.Response(429, request=request), body=None
    )


def _litellm_rate_limit_error() -> litellm.exceptions.RateLimitError:
    return litellm.exceptions.RateLimitError(
        message="rate limited", llm_provider="openai", model="any-model"
    )


@pytest.fixture
def provider_sdks_not_importable(monkeypatch):
    # A None entry makes `import openai` and `import litellm.exceptions` raise
    # ImportError, as they do when one of the two packages is missing or broken.
    for name in PROVIDER_MODULES:
        monkeypatch.setitem(sys.modules, name, None)


@pytest.fixture
def provider_sdks_not_loaded(monkeypatch):
    # What a process looks like when no metric and no task has used a model.
    for name in PROVIDER_MODULES:
        monkeypatch.delitem(sys.modules, name)


@pytest.mark.parametrize(
    "make_error",
    [_openai_rate_limit_error, _litellm_rate_limit_error],
    ids=["openai", "litellm"],
)
def test_is_llm_provider_rate_limit_error__known_type__true(make_error):
    error = make_error()

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is True


@pytest.mark.parametrize(
    "make_error",
    [_openai_rate_limit_error, _litellm_rate_limit_error],
    ids=["openai", "litellm"],
)
def test_is_llm_provider_rate_limit_error__known_type_with_another_status__true(
    make_error,
):
    error = make_error()
    error.status_code = 503

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is True


def test_is_llm_provider_rate_limit_error__litellm_error_openai_not_importable__true(
    monkeypatch,
):
    error = _litellm_rate_limit_error()
    error.status_code = 503
    monkeypatch.setitem(sys.modules, "openai", None)

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is True


def test_is_llm_provider_rate_limit_error__status_code_429__true():
    error = ErrorWithStatusCode(429)

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is True


@pytest.mark.parametrize(
    "error",
    [ValueError("judge is unreachable"), ErrorWithStatusCode(500)],
    ids=["no-status-code", "status-code-500"],
)
def test_is_llm_provider_rate_limit_error__another_error__false(error):
    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is False


@pytest.mark.parametrize(
    "make_error,expected",
    [
        (lambda: ValueError("judge is unreachable"), False),
        (lambda: ErrorWithStatusCode(429), True),
        (_openai_rate_limit_error, True),
    ],
    ids=["another-error", "status-code-429", "openai-rate-limit-error"],
)
def test_is_llm_provider_rate_limit_error__any_error__imports_no_provider_sdk(
    monkeypatch, make_error, expected
):
    error = make_error()
    imported: List[str] = []
    real_import = builtins.__import__

    def recording_import(name: str, *args: Any, **kwargs: Any) -> Any:
        imported.append(name)
        return real_import(name, *args, **kwargs)

    with monkeypatch.context() as patched:
        patched.setattr(builtins, "__import__", recording_import)
        is_rate_limit_error = exception_analyzer.is_llm_provider_rate_limit_error(error)

    assert is_rate_limit_error is expected
    assert [name for name in imported if name.startswith(("openai", "litellm"))] == []


def test_is_llm_provider_rate_limit_error__sdks_not_loaded__leaves_them_unloaded(
    provider_sdks_not_loaded,
):
    error = ValueError("judge is unreachable")

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is False
    assert [name for name in PROVIDER_MODULES if name in sys.modules] == []


def test_is_llm_provider_rate_limit_error__another_error_sdks_not_importable__false(
    provider_sdks_not_importable,
):
    error = ValueError("judge is unreachable")

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is False


def test_is_llm_provider_rate_limit_error__status_code_429_sdks_not_importable__true(
    provider_sdks_not_importable,
):
    error = ErrorWithStatusCode(429)

    assert exception_analyzer.is_llm_provider_rate_limit_error(error) is True


def test_compute_metric_scores__sdks_not_importable__only_the_failing_metric_fails(
    provider_sdks_not_importable,
):
    results = _compute_metric_scores(
        scoring_metrics=[AlwaysPasses(), RaisesInScore()],
        mapped_scoring_inputs={"output": "answer"},
        scoring_key_mapping={},
        dataset_item_content={},
        task_output={"output": "answer"},
        trace_tool_context=None,
        error_tolerance=ErrorTolerance.METRIC_ERRORS,
    )

    assert results[0] == score_result.ScoreResult(name="always_passes", value=1.0)
    failed = results[1]
    assert failed.name == "raises_in_score"
    assert failed.scoring_failed is True
    assert failed.value == 0.0
    assert failed.reason == "judge is unreachable"


def test_evaluate_on_dict_items__sdks_not_importable__metric_error_is_tolerated(
    fake_backend, provider_sdks_not_importable
):
    result = evaluation.evaluate_on_dict_items(
        items=[{"input": "first"}, {"input": "second"}],
        task=lambda item: {"output": item["input"]},
        scoring_metrics=[AlwaysPasses(), RaisesInScore()],
    )

    assert len(result.test_results) == 2
    for test_result in result.test_results:
        scores = {score.name: score for score in test_result.score_results}
        assert scores["always_passes"].scoring_failed is False
        assert scores["always_passes"].value == 1.0
        assert scores["raises_in_score"].scoring_failed is True


def test_evaluate_on_dict_items__sdks_not_importable__task_error_is_the_one_raised(
    fake_backend, provider_sdks_not_importable
):
    def failing_task(item: Dict[str, Any]) -> Dict[str, Any]:
        raise ValueError("the task failed")

    with pytest.raises(ValueError, match="the task failed"):
        evaluation.evaluate_on_dict_items(
            items=[{"input": "first"}],
            task=failing_task,
            scoring_metrics=[AlwaysPasses()],
        )
