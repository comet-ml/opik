"""
Unit tests for ``opik.evaluation.evaluator.evaluate_resume``.

We mock the resume context (built upstream by ``prepare_resume_context``) and
``_evaluate_task`` (the shared execution helper). What we verify is the glue
between them: which items get resolved, which get filtered as already-done,
which trial counts get propagated, and how scoring is wired.
"""

import dataclasses
import logging
from unittest import mock

from opik.api_objects.dataset import dataset_item
from opik.evaluation import evaluation_result, evaluator, test_case, test_result
from opik.evaluation.metrics import score_result
from opik.evaluation.resume import context as resume_context
from opik.evaluation.types import ErrorTolerance


def _make_dataset(items):
    """Build a mock dataset/version whose stream returns ``items``."""
    dataset_ = mock.Mock()
    dataset_.dataset_items_count = len(items)
    dataset_.__internal_api__stream_items_as_dataclasses__ = mock.MagicMock(
        return_value=iter(items)
    )
    return dataset_


def _make_context(
    *,
    items_to_stream,
    completed_runs_by_item_id=None,
    default_runs_per_item=1,
    dataset_filter_string=None,
    nb_samples=None,
    candidate_dataset_item_ids=None,
    experiment_project_name=None,
    error_tolerance=ErrorTolerance.METRIC_ERRORS,
):
    experiment = mock.Mock()
    experiment.project_name = experiment_project_name
    return resume_context.ResumeContext(
        experiment=experiment,
        dataset=_make_dataset(items_to_stream),
        completed_runs_by_item_id=completed_runs_by_item_id or {},
        default_runs_per_item=default_runs_per_item,
        dataset_filter_string=dataset_filter_string,
        nb_samples=nb_samples,
        candidate_dataset_item_ids=candidate_dataset_item_ids,
        error_tolerance=error_tolerance,
    )


def _new_test_result(item_id: str, trace_id: str, score: float):
    """Build a TestResult mimicking one freshly produced by ``_evaluate_task``."""
    return test_result.TestResult(
        test_case=test_case.TestCase(
            trace_id=trace_id,
            dataset_item_id=item_id,
            task_output={"output": "x"},
            dataset_item_content={"id": item_id},
        ),
        score_results=[score_result.ScoreResult(name="equals_metric", value=score)],
        trial_id=0,
    )


def _previous_test_result(item_id: str, trace_id: str, score: float):
    """Build a TestResult mimicking one reconstructed from a prior run."""
    return _new_test_result(item_id, trace_id, score)


def _evaluation_result_from(test_results, experiment):
    return evaluation_result.EvaluationResult(
        dataset_id="dataset-id",
        experiment_id=experiment.id,
        experiment_name="exp-name",
        test_results=test_results,
        experiment_url="http://example/exp",
        trial_count=1,
        experiment_scores=[],
    )


class TestEvaluateResumeHappyFlow:
    def test_pending_items_executed_with_remaining_run_counts(self):
        items = [
            dataset_item.DatasetItem(id="done"),
            dataset_item.DatasetItem(id="partial"),
            dataset_item.DatasetItem(id="fresh"),
        ]
        context = _make_context(
            items_to_stream=items,
            completed_runs_by_item_id={"done": 3, "partial": 1},
            default_runs_per_item=3,
        )
        empty_new_result = _evaluation_result_from([], context.experiment)

        def task(data):
            return {"output": "x"}

        with (
            mock.patch.object(
                evaluator.resume_module, "prepare_resume_context", return_value=context
            ),
            mock.patch.object(
                evaluator, "_evaluate_task", return_value=empty_new_result
            ) as mock_evaluate_task,
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume(
                "exp-1",
                task=task,
                scoring_key_mapping={"input": "user_question"},
            )

        call_kwargs = mock_evaluate_task.call_args.kwargs
        forwarded = list(call_kwargs["items_iter"])
        pending_ids = [item.id for item in forwarded]
        # done item filtered out; partial + fresh forwarded
        assert pending_ids == ["partial", "fresh"]
        # partial had 1 of 3 done → only 2 missing runs replay; fresh runs
        # the full 3.
        runs = [item.execution_policy.runs_per_item for item in forwarded]
        assert runs == [2, 3]
        assert call_kwargs["total_items"] == 2
        # context + user-supplied scoring_key_mapping wired through
        assert call_kwargs["experiment"] is context.experiment
        assert call_kwargs["dataset"] is context.dataset
        assert call_kwargs["trial_count"] == 3
        assert call_kwargs["scoring_key_mapping"] == {"input": "user_question"}
        assert call_kwargs["source"] == "experiment"

    def test_logs_info_and_calls_task_with_no_pending_items(self, capture_log):
        items = [dataset_item.DatasetItem(id="done")]
        context = _make_context(
            items_to_stream=items,
            completed_runs_by_item_id={"done": 1},
            default_runs_per_item=1,
        )
        empty_new_result = _evaluation_result_from([], context.experiment)

        with (
            mock.patch.object(
                evaluator.resume_module, "prepare_resume_context", return_value=context
            ),
            mock.patch.object(
                evaluator, "_evaluate_task", return_value=empty_new_result
            ) as mock_evaluate_task,
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        call_kwargs = mock_evaluate_task.call_args.kwargs
        assert list(call_kwargs["items_iter"]) == []
        assert call_kwargs["total_items"] == 0
        assert any(
            "already fully evaluated" in record.message
            and record.levelno == logging.INFO
            for record in capture_log.records
        )


class TestItemResolutionPathSelection:
    def test_candidate_ids_present__resolved_via_explicit_ids(self):
        items = [dataset_item.DatasetItem(id=f"ck-{i}") for i in range(3)]
        context = _make_context(
            items_to_stream=items,
            candidate_dataset_item_ids=["ck-0", "ck-1", "ck-2"],
            # filter + nb_samples must be ignored when checkpoint pins the set
            dataset_filter_string="tags contains 'ignored'",
            nb_samples=99,
        )

        with (
            mock.patch.object(
                evaluator.resume_module, "prepare_resume_context", return_value=context
            ),
            mock.patch.object(evaluator, "_evaluate_task"),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        context.dataset.__internal_api__stream_items_as_dataclasses__.assert_called_once_with(
            nb_samples=None,
            dataset_item_ids=["ck-0", "ck-1", "ck-2"],
            batch_size=mock.ANY,
            filter_string=None,
        )

    def test_no_checkpoint__resolved_via_filter_and_nb_samples(self):
        items = [dataset_item.DatasetItem(id="i-0")]
        context = _make_context(
            items_to_stream=items,
            candidate_dataset_item_ids=None,
            dataset_filter_string="tags contains 'eval'",
            nb_samples=10,
        )

        with (
            mock.patch.object(
                evaluator.resume_module, "prepare_resume_context", return_value=context
            ),
            mock.patch.object(evaluator, "_evaluate_task"),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        context.dataset.__internal_api__stream_items_as_dataclasses__.assert_called_once_with(
            nb_samples=10,
            dataset_item_ids=None,
            batch_size=mock.ANY,
            filter_string="tags contains 'eval'",
        )

    def test_evaluate_resume__empty_checkpoint__selects_no_items(
        self, nonempty_dataset_version_with_mock_stream
    ):
        version, stream = nonempty_dataset_version_with_mock_stream
        context = dataclasses.replace(
            _make_context(items_to_stream=[], candidate_dataset_item_ids=[]),
            dataset=version,
        )
        empty_new_result = _evaluation_result_from([], context.experiment)

        with (
            mock.patch.object(
                evaluator.resume_module, "prepare_resume_context", return_value=context
            ),
            mock.patch.object(
                evaluator, "_evaluate_task", return_value=empty_new_result
            ) as evaluate_task,
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "unused"})

        assert list(evaluate_task.call_args.kwargs["items_iter"]) == []
        assert evaluate_task.call_args.kwargs["total_items"] == 0
        stream.assert_not_called()


class TestMergeWithPreviouslyCompleted:
    def test_no_previous_items__returns_only_new_test_results(self):
        context = _make_context(
            items_to_stream=[dataset_item.DatasetItem(id="fresh")],
            completed_runs_by_item_id={},  # no prior runs to merge
        )
        fresh_only = _new_test_result("fresh", "trace-fresh", score=1.0)
        new_result = _evaluation_result_from([fresh_only], context.experiment)

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            result = evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        # No prior runs to merge → returned result mirrors ``new_result``.
        assert [r.test_case.trace_id for r in result.test_results] == ["trace-fresh"]

    def test_with_previous_items__merges_into_returned_test_results(self):
        context = _make_context(
            items_to_stream=[
                dataset_item.DatasetItem(id="done"),
                dataset_item.DatasetItem(id="pending"),
            ],
            completed_runs_by_item_id={"done": 1, "pending": 0},
            default_runs_per_item=1,
        )
        pending_run_result = _new_test_result("pending", "trace-pending-new", score=1.0)
        new_result = _evaluation_result_from([pending_run_result], context.experiment)
        reconstructed = [
            _previous_test_result("done", "trace-done-old", score=1.0),
        ]

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ) as mock_reconstruct,
        ):
            result = evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        # ``reconstruct_previous_test_results`` is now called unconditionally
        # — every completed run from the backend gets reconstructed and the
        # function returns ``[]`` when nothing qualifies.
        mock_reconstruct.assert_called_once()

        # Result contains reconstructed-first, then new — both items present.
        trace_ids = [r.test_case.trace_id for r in result.test_results]
        assert trace_ids == ["trace-done-old", "trace-pending-new"]
        # Identity-preserved fields are reused from the slice result.
        assert result.experiment_id == new_result.experiment_id
        assert result.experiment_url == new_result.experiment_url

    def test_partial_items__only_missing_runs_replayed_and_completed_runs_reconstructed(
        self,
    ):
        """Trials are independent: a partially-completed item replays only
        its missing runs and reconstructs its completed runs alongside the
        fully-completed items."""
        context = _make_context(
            items_to_stream=[
                dataset_item.DatasetItem(id="done"),
                dataset_item.DatasetItem(id="partial"),
            ],
            # 'partial' has 1 of 3 trials done → 2 missing runs.
            completed_runs_by_item_id={"done": 3, "partial": 1},
            default_runs_per_item=3,
        )
        # The engine replays only the 2 missing runs for 'partial'.
        redone_results = [
            _new_test_result("partial", f"trace-partial-new-{i}", score=1.0)
            for i in range(2)
        ]
        new_result = _evaluation_result_from(redone_results, context.experiment)
        # Reconstruction now returns 3 completed runs of 'done' + the 1
        # completed run of 'partial'.
        reconstructed = [
            _previous_test_result("done", f"trace-done-old-{i}", score=1.0)
            for i in range(3)
        ] + [_previous_test_result("partial", "trace-partial-old-0", score=1.0)]

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ),
        ):
            result = evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        # Final test_results: 3 reconstructed for 'done' + 1 reconstructed
        # for 'partial' + 2 fresh for 'partial' = 6.
        assert len(result.test_results) == 6
        assert (
            sum(1 for r in result.test_results if r.test_case.dataset_item_id == "done")
            == 3
        )
        assert (
            sum(
                1
                for r in result.test_results
                if r.test_case.dataset_item_id == "partial"
            )
            == 3
        )

    def test_experiment_scoring_functions__computed_over_merged_set(self):
        context = _make_context(
            items_to_stream=[
                dataset_item.DatasetItem(id="done"),
                dataset_item.DatasetItem(id="partial"),
            ],
            completed_runs_by_item_id={"done": 1, "partial": 0},
            default_runs_per_item=1,
        )
        new_result = _evaluation_result_from(
            [_new_test_result("partial", "trace-partial-new", score=1.0)],
            context.experiment,
        )
        reconstructed = [
            _previous_test_result("done", "trace-done-old", score=0.0),
        ]
        seen_test_results = []

        def mean_score(test_results):
            seen_test_results.extend(test_results)
            mean = sum(tr.score_results[0].value for tr in test_results) / len(
                test_results
            )
            return score_result.ScoreResult(name="mean_equals", value=mean)

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ),
        ):
            result = evaluator.evaluate_resume(
                "exp-1",
                task=lambda _: {"output": "x"},
                experiment_scoring_functions=[mean_score],
            )

        # Aggregate saw both reconstructed and freshly-executed results.
        assert {tr.test_case.dataset_item_id for tr in seen_test_results} == {
            "done",
            "partial",
        }
        # Aggregate value reflects the merged set (mean of 1.0 and 0.0).
        assert len(result.experiment_scores) == 1
        assert result.experiment_scores[0].name == "mean_equals"
        assert result.experiment_scores[0].value == 0.5
        # Merged aggregates were logged to the backend on the experiment.
        context.experiment.log_experiment_scores.assert_called_once()
        logged_kwargs = context.experiment.log_experiment_scores.call_args.kwargs
        assert logged_kwargs["score_results"][0].name == "mean_equals"
        assert logged_kwargs["score_results"][0].value == 0.5


class TestErrorToleranceIsInherited:
    """A resumed run must continue with the tolerance the original run chose."""

    def _resume_and_capture_evaluate_task_kwargs(self, context):
        new_result = _evaluation_result_from([], context.experiment)
        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(
                evaluator, "_evaluate_task", return_value=new_result
            ) as mock_evaluate_task,
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        return mock_evaluate_task.call_args.kwargs

    def test_tolerant_original_run__resume_stays_tolerant(self):
        context = _make_context(
            items_to_stream=[dataset_item.DatasetItem(id="pending")],
            error_tolerance=ErrorTolerance.ALL_SCORING_ERRORS,
        )

        kwargs = self._resume_and_capture_evaluate_task_kwargs(context)

        assert kwargs["error_tolerance"] is ErrorTolerance.ALL_SCORING_ERRORS

    def test_strict_original_run__resume_stays_strict(self):
        context = _make_context(
            items_to_stream=[dataset_item.DatasetItem(id="pending")],
            error_tolerance=ErrorTolerance.METRIC_ERRORS,
        )

        kwargs = self._resume_and_capture_evaluate_task_kwargs(context)

        assert kwargs["error_tolerance"] is ErrorTolerance.METRIC_ERRORS


class TestFailedCountIncompleteOnResume:
    """Reconstructed prior runs omit unpersisted scoring failures, so resume
    results must flag ``failed_count`` as incomplete whenever prior items
    were reconstructed."""

    def test_reconstructed_prior_items__flags_failed_count_incomplete(self):
        context = _make_context(
            items_to_stream=[
                dataset_item.DatasetItem(id="done"),
                dataset_item.DatasetItem(id="pending"),
            ],
            completed_runs_by_item_id={"done": 1, "pending": 0},
            default_runs_per_item=1,
        )
        pending_run_result = _new_test_result(
            "pending", "trace-pending-new", score=0.75
        )
        new_result = _evaluation_result_from([pending_run_result], context.experiment)
        # Prior completed item whose score failed before interruption has no stored feedback.
        reconstructed = [
            test_result.TestResult(
                test_case=test_case.TestCase(
                    trace_id="trace-done-old",
                    dataset_item_id="done",
                    task_output={"output": "x"},
                    dataset_item_content={"id": "done"},
                ),
                score_results=[],
                trial_id=0,
            )
        ]

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ),
        ):
            result = evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        assert result.failed_count_incomplete is True
        aggregated_view = result.aggregate_evaluation_scores()
        assert aggregated_view.failed_count_incomplete is True
        assert aggregated_view.aggregated_scores["equals_metric"].mean == 0.75
        assert aggregated_view.aggregated_scores["equals_metric"].failed_count == 0
        assert (
            aggregated_view.aggregated_scores["equals_metric"].failed_count_incomplete
            is True
        )
        grouped_view = result.group_by_dataset_item_view()
        assert (
            grouped_view.dataset_items["pending"]
            .scores["equals_metric"]
            .failed_count_incomplete
            is True
        )

    def test_no_reconstructed_prior_items__failed_count_remains_complete(self):
        context = _make_context(
            items_to_stream=[dataset_item.DatasetItem(id="pending")],
            completed_runs_by_item_id={"pending": 0},
            default_runs_per_item=1,
        )
        pending_run_result = _new_test_result(
            "pending", "trace-pending-new", score=0.75
        )
        new_result = _evaluation_result_from([pending_run_result], context.experiment)

        with (
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(evaluator, "_evaluate_task", return_value=new_result),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=[],
            ),
        ):
            result = evaluator.evaluate_resume("exp-1", task=lambda _: {"output": "x"})

        assert result.failed_count_incomplete is False
        aggregated_view = result.aggregate_evaluation_scores()
        assert aggregated_view.failed_count_incomplete is False
        assert (
            aggregated_view.aggregated_scores["equals_metric"].failed_count_incomplete
            is False
        )
        grouped_view = result.group_by_dataset_item_view()
        assert (
            grouped_view.dataset_items["pending"]
            .scores["equals_metric"]
            .failed_count_incomplete
            is False
        )

    def test_evaluate_resume__verbose_2_with_reconstructed_items__renders_merged_incomplete_statistics(
        self, monkeypatch
    ):
        import io
        import re
        from opik.evaluation import report

        done_item = dataset_item.DatasetItem(id="done", input={"q": "a"})
        pending_item = dataset_item.DatasetItem(id="pending", input={"q": "b"})
        context = _make_context(
            items_to_stream=[done_item, pending_item],
            completed_runs_by_item_id={"done": 1, "pending": 0},
            default_runs_per_item=1,
        )
        context.dataset.name = "resumed-dataset"
        context.experiment.id = "exp-1"
        context.experiment.name = "exp-name"

        pending_run_result = _new_test_result("pending", "trace-pending-new", score=1.0)
        reconstructed = [
            _previous_test_result("done", "trace-done-old", score=0.5),
        ]

        output = io.StringIO()
        test_console = report.console.Console(file=output, width=200)
        monkeypatch.setattr(report.console, "Console", lambda: test_console)

        mock_engine = mock.Mock()
        mock_engine.run_and_score.return_value = [pending_run_result]

        with (
            mock.patch.object(evaluator.opik_client, "get_global_client"),
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ),
            mock.patch.object(
                evaluator.engine,
                "EvaluationEngine",
                return_value=mock_engine,
            ),
            mock.patch.object(evaluator, "_get_experiment_url", return_value=None),
            mock.patch.object(evaluator, "_try_notifying_about_experiment_completion"),
        ):
            result = evaluator.evaluate_resume(
                "exp-1",
                task=lambda _: {"output": "x"},
                verbose=2,
            )

        assert result.failed_count_incomplete is True
        rendered = output.getvalue()
        assert "Evaluation statistics for resumed-dataset" in rendered
        stats_section = rendered.split("Evaluation statistics for resumed-dataset", 1)[
            1
        ]
        row = next(
            line for line in stats_section.splitlines() if "equals_metric" in line
        )
        cells = [cell.strip() for cell in re.split(r"[│┃]", row) if cell.strip()]
        assert cells[0] == "equals_metric"
        # Mean across reconstructed (0.5) and newly executed (1.0) trials = 0.7500
        assert cells[1] == "0.7500"
        assert cells[-1] == "0 (incomplete)"


class TestEvaluateResumeDisplayOutput:
    @staticmethod
    def _run_resume_with_console(
        monkeypatch,
        *,
        verbose: int,
        experiment_url=None,
        experiment_scoring_functions=None,
    ) -> str:
        import io
        from opik.evaluation import report

        done_item = dataset_item.DatasetItem(id="done", input={"q": "a"})
        pending_item = dataset_item.DatasetItem(id="pending", input={"q": "b"})
        context = _make_context(
            items_to_stream=[done_item, pending_item],
            completed_runs_by_item_id={"done": 1, "pending": 0},
            default_runs_per_item=1,
        )
        context.dataset.name = "resumed-dataset"
        context.experiment.id = "exp-1"
        context.experiment.name = "exp-name"

        pending_run_result = _new_test_result("pending", "trace-pending-new", score=1.0)
        reconstructed = [
            _previous_test_result("done", "trace-done-old", score=0.5),
        ]

        output = io.StringIO()
        test_console = report.console.Console(file=output, width=200)
        monkeypatch.setattr(report.console, "Console", lambda: test_console)

        mock_engine = mock.Mock()
        mock_engine.run_and_score.return_value = [pending_run_result]

        with (
            mock.patch.object(evaluator.opik_client, "get_global_client"),
            mock.patch.object(
                evaluator.resume_module,
                "prepare_resume_context",
                return_value=context,
            ),
            mock.patch.object(
                evaluator.resume_merge,
                "reconstruct_previous_test_results",
                return_value=reconstructed,
            ),
            mock.patch.object(
                evaluator.engine,
                "EvaluationEngine",
                return_value=mock_engine,
            ),
            mock.patch.object(
                evaluator, "_get_experiment_url", return_value=experiment_url
            ),
            mock.patch.object(evaluator, "_try_notifying_about_experiment_completion"),
        ):
            evaluator.evaluate_resume(
                "exp-1",
                task=lambda _: {"output": "x"},
                experiment_scoring_functions=experiment_scoring_functions,
                verbose=verbose,
            )

        return output.getvalue()

    def test_evaluate_resume__verbose_2_with_reconstructed_items__does_not_render_slice_only_panel_before_merged_statistics(
        self, monkeypatch
    ):
        rendered = self._run_resume_with_console(monkeypatch, verbose=2)

        assert "resumed-dataset (1 samples)" not in rendered
        assert "Number of samples: 1" not in rendered
        assert "equals_metric: 1.0000 (avg)" not in rendered
        assert rendered.count("Uploading results to Opik ...") == 1
        assert "resumed-dataset (2 samples)" in rendered
        assert "Number of samples: 2" in rendered
        assert "equals_metric: 0.7500 (avg)" in rendered
        assert "Evaluation statistics for resumed-dataset" in rendered

    def test_evaluate_resume__verbose_1_with_reconstructed_items__renders_merged_summary_and_experiment_scores_once(
        self, monkeypatch
    ):
        def item_count_score(test_results):
            return score_result.ScoreResult(
                name="merged_count", value=float(len(test_results))
            )

        rendered = self._run_resume_with_console(
            monkeypatch,
            verbose=1,
            experiment_url="https://opik.example/exp-1",
            experiment_scoring_functions=[item_count_score],
        )

        assert rendered.count("Uploading results to Opik ...") == 1
        assert rendered.count("in your Opik dashboard") == 1
        assert "resumed-dataset (2 samples)" in rendered
        assert "equals_metric: 0.7500 (avg)" in rendered
        assert "merged_count: 2.0000" in rendered
        assert "merged_count: 1.0000" not in rendered
        assert "Evaluation statistics for" not in rendered

    def test_evaluate_resume__verbose_0_with_reconstructed_items__suppresses_summary_and_statistics(
        self, monkeypatch
    ):
        rendered = self._run_resume_with_console(
            monkeypatch,
            verbose=0,
            experiment_url="https://opik.example/exp-1",
        )

        assert "resumed-dataset" not in rendered
        assert "Uploading results to Opik ..." not in rendered
        assert "Evaluation statistics for" not in rendered
        assert rendered.count("in your Opik dashboard") == 1
