from opik_optimizer import MultiMetricObjective


def test_task_span_is_forwarded_to_callable_sub_metrics():
    span = object()

    def span_metric(dataset_item, llm_output, *, task_span=None):
        return float(task_span is span)

    def output_metric(dataset_item, llm_output):
        return float(llm_output == "ok")

    objective = MultiMetricObjective(
        metrics=[span_metric, output_metric], weights=[0.75, 0.25]
    )
    result = objective({"llm_output": "ok", "task_span": span}, "ok")

    assert result.value == 1.0
    raw = result.metadata["raw_score_results"]
    assert [score.value for score in raw] == [1.0, 1.0]


def test_callable_without_task_span_keeps_two_argument_call():
    def output_metric(dataset_item, llm_output):
        return 1.0

    objective = MultiMetricObjective(metrics=[output_metric])
    result = objective({"task_span": object()}, "ok")

    assert result.value == 1.0
