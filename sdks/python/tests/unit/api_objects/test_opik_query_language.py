import pytest
import json
from opik.api_objects.opik_query_language import OpikQueryLanguage


# ============================================================
# Trace OQL tests
# ============================================================


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        ('name = "test"', [{"field": "name", "operator": "=", "value": "test"}]),
        (
            "usage.total_tokens > 100",
            [{"field": "usage.total_tokens", "operator": ">", "value": "100"}],
        ),
        (
            'tags contains "important"',
            [{"field": "tags", "operator": "contains", "value": "important"}],
        ),
        (
            'output not_contains "error"',
            [{"field": "output", "operator": "not_contains", "value": "error"}],
        ),
        (
            "feedback_scores >= 4.5",
            [{"field": "feedback_scores", "operator": ">=", "value": "4.5"}],
        ),
        (
            'feedback_scores."Answer Relevance" < 0.8',
            [
                {
                    "field": "feedback_scores",
                    "key": "Answer Relevance",
                    "operator": "<",
                    "value": "0.8",
                }
            ],
        ),
        (
            'feedback_scores."Escaped ""Quote""" < 0.8',
            [
                {
                    "field": "feedback_scores",
                    "key": 'Escaped "Quote"',
                    "operator": "<",
                    "value": "0.8",
                }
            ],
        ),
        (
            'name = "test" AND tags contains "important"  ',
            [
                {"field": "name", "operator": "=", "value": "test"},
                {"field": "tags", "operator": "contains", "value": "important"},
            ],
        ),
        (
            'feedback_scores."Escaped ""Quote""" < 0.8 and feedback_scores >= 4.5',
            [
                {
                    "field": "feedback_scores",
                    "key": 'Escaped "Quote"',
                    "operator": "<",
                    "value": "0.8",
                },
                {"field": "feedback_scores", "operator": ">=", "value": "4.5"},
            ],
        ),
        (
            'id starts_with "123456" and id ends_with "789012"',
            [
                {"field": "id", "operator": "starts_with", "value": "123456"},
                {"field": "id", "operator": "ends_with", "value": "789012"},
            ],
        ),
        # Trace-specific fields
        (
            'thread_id = "thread_123"',
            [{"field": "thread_id", "operator": "=", "value": "thread_123"}],
        ),
        (
            'guardrails contains "safety"',
            [{"field": "guardrails", "operator": "contains", "value": "safety"}],
        ),
        (
            "llm_span_count > 5",
            [{"field": "llm_span_count", "operator": ">", "value": "5"}],
        ),
        (
            "created_at > 1234567890",
            [{"field": "created_at", "operator": ">", "value": "1234567890"}],
        ),
        (
            "last_updated_at <= 9876543210",
            [{"field": "last_updated_at", "operator": "<=", "value": "9876543210"}],
        ),
        (
            'experiment_id = "exp_001"',
            [{"field": "experiment_id", "operator": "=", "value": "exp_001"}],
        ),
        (
            "span_feedback_scores.accuracy > 0.9",
            [
                {
                    "field": "span_feedback_scores",
                    "key": "accuracy",
                    "operator": ">",
                    "value": "0.9",
                }
            ],
        ),
        (
            "span_feedback_scores.my_metric is_empty",
            [
                {
                    "field": "span_feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                }
            ],
        ),
        (
            'annotation_queue_ids contains "queue_1"',
            [
                {
                    "field": "annotation_queue_ids",
                    "operator": "contains",
                    "value": "queue_1",
                }
            ],
        ),
        (
            "total_estimated_cost > 0 AND duration > 100",
            [
                {"field": "total_estimated_cost", "operator": ">", "value": "0"},
                {"field": "duration", "operator": ">", "value": "100"},
            ],
        ),
        (
            'input_json.model = "gpt-4"',
            [
                {
                    "field": "input_json",
                    "key": "model",
                    "operator": "=",
                    "value": "gpt-4",
                }
            ],
        ),
        (
            'output_json.result contains "success"',
            [
                {
                    "field": "output_json",
                    "key": "result",
                    "operator": "contains",
                    "value": "success",
                }
            ],
        ),
        # is_empty/is_not_empty operators
        (
            "feedback_scores.my_metric is_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                }
            ],
        ),
        (
            "feedback_scores.my_metric is_not_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_not_empty",
                    "value": "",
                }
            ],
        ),
        (
            'feedback_scores."Answer Relevance" is_empty',
            [
                {
                    "field": "feedback_scores",
                    "key": "Answer Relevance",
                    "operator": "is_empty",
                    "value": "",
                }
            ],
        ),
        (
            "feedback_scores.my_metric is_empty AND feedback_scores.other_metric is_not_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "other_metric",
                    "operator": "is_not_empty",
                    "value": "",
                },
            ],
        ),
        (
            "feedback_scores.my_metric is_empty AND feedback_scores.other_metric > 0.5",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "other_metric",
                    "operator": ">",
                    "value": "0.5",
                },
            ],
        ),
        (
            "feedback_scores.accuracy > 0.8 AND feedback_scores.user_frustration is_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": ">",
                    "value": "0.8",
                },
                {
                    "field": "feedback_scores",
                    "key": "user_frustration",
                    "operator": "is_empty",
                    "value": "",
                },
            ],
        ),
        (
            "feedback_scores.my_metric is_not_empty AND feedback_scores.my_metric >= 0.5",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_not_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": ">=",
                    "value": "0.5",
                },
            ],
        ),
        (
            'feedback_scores."Answer Relevance" is_empty AND feedback_scores."Answer Relevance" < 0.5',
            [
                {
                    "field": "feedback_scores",
                    "key": "Answer Relevance",
                    "operator": "is_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "Answer Relevance",
                    "operator": "<",
                    "value": "0.5",
                },
            ],
        ),
        (
            "feedback_scores.accuracy >= 0.7 AND feedback_scores.relevance is_not_empty AND feedback_scores.quality > 0.5",
            [
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": ">=",
                    "value": "0.7",
                },
                {
                    "field": "feedback_scores",
                    "key": "relevance",
                    "operator": "is_not_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "quality",
                    "operator": ">",
                    "value": "0.5",
                },
            ],
        ),
        (
            'name = "test" AND feedback_scores.my_metric is_empty AND duration > 100',
            [
                {"field": "name", "operator": "=", "value": "test"},
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                },
                {"field": "duration", "operator": ">", "value": "100"},
            ],
        ),
        # error_info operators
        (
            "error_info is_empty",
            [{"field": "error_info", "operator": "is_empty", "value": ""}],
        ),
        (
            "error_info is_not_empty",
            [{"field": "error_info", "operator": "is_not_empty", "value": ""}],
        ),
        # comments operators
        (
            "comments is_empty",
            [{"field": "comments", "operator": "is_empty", "value": ""}],
        ),
        (
            "comments is_not_empty",
            [{"field": "comments", "operator": "is_not_empty", "value": ""}],
        ),
        # tags with list operators
        (
            "tags is_empty",
            [{"field": "tags", "operator": "is_empty", "value": ""}],
        ),
        (
            "tags is_not_empty",
            [{"field": "tags", "operator": "is_not_empty", "value": ""}],
        ),
        ('name != "test"', [{"field": "name", "operator": "!=", "value": "test"}]),
        ('name!="test"', [{"field": "name", "operator": "!=", "value": "test"}]),
        ('name !="test"', [{"field": "name", "operator": "!=", "value": "test"}]),
        ("duration!=5", [{"field": "duration", "operator": "!=", "value": "5"}]),
        (
            'metadata.model!="gpt-4"',
            [
                {
                    "field": "metadata",
                    "key": "model",
                    "operator": "!=",
                    "value": "gpt-4",
                }
            ],
        ),
    ],
)
def test_trace_oql__valid_filters(filter_string, expected):
    oql = OpikQueryLanguage.for_traces(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)

    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        ('invalid_field.key = "value"', r"Field invalid_field\.key is not supported.*"),
        ("name = test", r"Invalid value.*"),
        (
            "usage.invalid_metric = 100",
            r"When querying usage, invalid_metric is not supported.*",
        ),
        ('name = "test" extra_stuff', r"Invalid filter string, trailing characters.*"),
        (
            'feedback_scores."Unterminated Quote < 0.8',
            r'Missing closing quote for: "Unterminated Quote < 0.8',
        ),
        (
            'name = "test" and name = "other" extra_stuff',
            r"Invalid filter string, trailing characters.*",
        ),
        (
            'name = "test" OR name = "other"',
            r"Invalid filter string, OR is not currently supported",
        ),
        (
            'error_info = "something"',
            r"Operator = is not supported for field error_info.*",
        ),
        (
            'comments = "something"',
            r"Operator = is not supported for field comments.*",
        ),
        (
            'comments contains "something"',
            r"Operator contains is not supported for field comments.*",
        ),
        (
            'comments!="something"',
            r"Operator != is not supported for field comments.*",
        ),
        ('name ! "test"', r"Operator ! is not supported for field name.*"),
        # Incomplete filters must raise ValueError (not IndexError)
        ("duration >", r"Incomplete filter string.*"),
        ("duration >=", r"Incomplete filter string.*"),
        ("name =", r"Incomplete filter string.*"),
        ("duration > 5 and", r"Incomplete filter string.*"),
        # Whitespace-only query takes the full parser path (unlike None/""),
        # and must still fail cleanly rather than raising IndexError.
        ("   ", r"Incomplete filter string.*"),
        # A dictionary separator with nothing after it leaves the cursor past the
        # end of the string, which the key parsing then indexed directly.
        ("metadata.", r"Incomplete filter string.*expected a key.*"),
        ("feedback_scores.", r"Incomplete filter string.*expected a key.*"),
        ("usage.", r"Incomplete filter string.*expected a key.*"),
        ("name.", r"Incomplete filter string.*expected a key.*"),
        (".", r"Incomplete filter string.*expected a key.*"),
        # Unterminated quoted values (keys already covered above).
        # Raised from _is_valid_escaped_key_char while scanning the value.
        (
            'name = "hello',
            r'Missing closing quote for: "hello',
        ),
        # Malformed negative numbers
        ("duration > -", r"Expected a number after '-' in filter value"),
        ("duration > --5", r"Expected a number after '-' in filter value"),
        ("duration > - 5", r"Expected a number after '-' in filter value"),
        # Decimal point with no digits after it
        ("duration > 5.", r"Expected digits after decimal point in filter value"),
        ("duration > -5.", r"Expected digits after decimal point in filter value"),
    ],
)
def test_trace_oql__invalid_filters(filter_string, error_pattern):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_traces(filter_string)


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        (
            "duration > -5",
            [{"field": "duration", "operator": ">", "value": "-5"}],
        ),
        (
            "total_estimated_cost < -0.1",
            [{"field": "total_estimated_cost", "operator": "<", "value": "-0.1"}],
        ),
        (
            "duration = -1",
            [{"field": "duration", "operator": "=", "value": "-1"}],
        ),
    ],
)
def test_trace_oql__negative_numeric_values(filter_string, expected):
    oql = OpikQueryLanguage.for_traces(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)
    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, expected_value",
    [
        # Doubled double-quotes inside a value must unescape, same as keys.
        ('name = "say ""hi"" there"', 'say "hi" there'),
        ('name = """quoted"""', '"quoted"'),
        ('name = ""', ""),
    ],
)
def test_trace_oql__escaped_quotes_in_value(filter_string, expected_value):
    oql = OpikQueryLanguage.for_traces(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert parsed[0]["value"] == expected_value


@pytest.mark.parametrize("filter_string", [None, ""])
def test_trace_oql__empty_filter(filter_string):
    oql = OpikQueryLanguage.for_traces(filter_string)
    assert oql.parsed_filters is None


# ============================================================
# Span OQL tests
# ============================================================


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        ('name = "test"', [{"field": "name", "operator": "=", "value": "test"}]),
        (
            "usage.total_tokens > 100",
            [{"field": "usage.total_tokens", "operator": ">", "value": "100"}],
        ),
        (
            'tags contains "important"',
            [{"field": "tags", "operator": "contains", "value": "important"}],
        ),
        (
            'output not_contains "error"',
            [{"field": "output", "operator": "not_contains", "value": "error"}],
        ),
        (
            "feedback_scores >= 4.5",
            [{"field": "feedback_scores", "operator": ">=", "value": "4.5"}],
        ),
        # Span-specific fields
        (
            'type = "llm"',
            [{"field": "type", "operator": "=", "value": "llm", "type": "enum"}],
        ),
        (
            'model = "gpt-4"',
            [{"field": "model", "operator": "=", "value": "gpt-4"}],
        ),
        (
            'provider = "openai"',
            [{"field": "provider", "operator": "=", "value": "openai"}],
        ),
        (
            'trace_id = "trace-456"',
            [{"field": "trace_id", "operator": "=", "value": "trace-456"}],
        ),
        (
            'model contains "gpt" AND provider = "openai"',
            [
                {"field": "model", "operator": "contains", "value": "gpt"},
                {"field": "provider", "operator": "=", "value": "openai"},
            ],
        ),
        (
            'type = "llm" AND total_estimated_cost > 0',
            [
                {"field": "type", "operator": "=", "value": "llm", "type": "enum"},
                {"field": "total_estimated_cost", "operator": ">", "value": "0"},
            ],
        ),
        (
            'type = "llm" AND total_estimated_cost > 0 AND provider = "openai"',
            [
                {"field": "type", "operator": "=", "value": "llm", "type": "enum"},
                {"field": "total_estimated_cost", "operator": ">", "value": "0"},
                {"field": "provider", "operator": "=", "value": "openai"},
            ],
        ),
        # Shared fields that also exist in spans
        (
            'id starts_with "123456" and id ends_with "789012"',
            [
                {"field": "id", "operator": "starts_with", "value": "123456"},
                {"field": "id", "operator": "ends_with", "value": "789012"},
            ],
        ),
        (
            "duration > 100",
            [{"field": "duration", "operator": ">", "value": "100"}],
        ),
        (
            'metadata.key = "value"',
            [
                {
                    "field": "metadata",
                    "key": "key",
                    "operator": "=",
                    "value": "value",
                }
            ],
        ),
        (
            'input_json.model = "gpt-4"',
            [
                {
                    "field": "input_json",
                    "key": "model",
                    "operator": "=",
                    "value": "gpt-4",
                }
            ],
        ),
        (
            'output_json.result contains "success"',
            [
                {
                    "field": "output_json",
                    "key": "result",
                    "operator": "contains",
                    "value": "success",
                }
            ],
        ),
        # error_info
        (
            "error_info is_empty",
            [{"field": "error_info", "operator": "is_empty", "value": ""}],
        ),
        (
            "error_info is_not_empty",
            [{"field": "error_info", "operator": "is_not_empty", "value": ""}],
        ),
        # is_empty/is_not_empty for feedback_scores in spans
        (
            "feedback_scores.accuracy is_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": "is_empty",
                    "value": "",
                }
            ],
        ),
        (
            "feedback_scores.accuracy is_not_empty AND feedback_scores.accuracy > 0.8",
            [
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": "is_not_empty",
                    "value": "",
                },
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": ">",
                    "value": "0.8",
                },
            ],
        ),
        # tags operators
        (
            "tags is_empty",
            [{"field": "tags", "operator": "is_empty", "value": ""}],
        ),
        (
            "tags is_not_empty",
            [{"field": "tags", "operator": "is_not_empty", "value": ""}],
        ),
    ],
)
def test_span_oql__valid_filters(filter_string, expected):
    oql = OpikQueryLanguage.for_spans(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)

    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        ('invalid_field.key = "value"', r"Field invalid_field\.key is not supported.*"),
        ("name = test", r"Invalid value.*"),
        (
            "usage.invalid_metric = 100",
            r"When querying usage, invalid_metric is not supported.*",
        ),
        ('name = "test" extra_stuff', r"Invalid filter string, trailing characters.*"),
        (
            'name = "test" OR name = "other"',
            r"Invalid filter string, OR is not currently supported",
        ),
        (
            'error_info = "something"',
            r"Operator = is not supported for field error_info.*",
        ),
        (
            'type contains "llm"',
            r"Operator contains is not supported for field type.*",
        ),
        (
            # comments is not a span field, so the emptiness operators are rejected
            "comments is_empty",
            r"Operator is_empty is not supported.*",
        ),
        (
            # span_feedback_scores is not a dictionary field in SpanOQLConfig
            "span_feedback_scores.accuracy > 0.5",
            r"Field span_feedback_scores\.accuracy is not supported.*",
        ),
    ],
)
def test_span_oql__invalid_filters(filter_string, error_pattern):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_spans(filter_string)


@pytest.mark.parametrize("filter_string", [None, ""])
def test_span_oql__empty_filter(filter_string):
    oql = OpikQueryLanguage.for_spans(filter_string)
    assert oql.parsed_filters is None


# ============================================================
# Trace thread OQL tests
# ============================================================


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        (
            'id = "thread-123"',
            [{"field": "id", "operator": "=", "value": "thread-123"}],
        ),
        (
            'first_message contains "hello"',
            [{"field": "first_message", "operator": "contains", "value": "hello"}],
        ),
        (
            'last_message contains "goodbye"',
            [{"field": "last_message", "operator": "contains", "value": "goodbye"}],
        ),
        (
            "number_of_messages > 5",
            [{"field": "number_of_messages", "operator": ">", "value": "5"}],
        ),
        (
            "duration >= 1000",
            [{"field": "duration", "operator": ">=", "value": "1000"}],
        ),
        (
            "created_at > 1234567890",
            [{"field": "created_at", "operator": ">", "value": "1234567890"}],
        ),
        (
            "last_updated_at <= 9876543210",
            [{"field": "last_updated_at", "operator": "<=", "value": "9876543210"}],
        ),
        (
            "start_time > 1234567890",
            [{"field": "start_time", "operator": ">", "value": "1234567890"}],
        ),
        (
            "end_time < 9876543210",
            [{"field": "end_time", "operator": "<", "value": "9876543210"}],
        ),
        (
            "feedback_scores.accuracy > 0.8",
            [
                {
                    "field": "feedback_scores",
                    "key": "accuracy",
                    "operator": ">",
                    "value": "0.8",
                }
            ],
        ),
        (
            "feedback_scores.my_metric is_empty",
            [
                {
                    "field": "feedback_scores",
                    "key": "my_metric",
                    "operator": "is_empty",
                    "value": "",
                }
            ],
        ),
        (
            'status = "completed"',
            [
                {
                    "field": "status",
                    "operator": "=",
                    "value": "completed",
                    "type": "enum",
                }
            ],
        ),
        (
            'tags contains "important"',
            [{"field": "tags", "operator": "contains", "value": "important"}],
        ),
        (
            "tags is_empty",
            [{"field": "tags", "operator": "is_empty", "value": ""}],
        ),
        (
            'annotation_queue_ids contains "queue_1"',
            [
                {
                    "field": "annotation_queue_ids",
                    "operator": "contains",
                    "value": "queue_1",
                }
            ],
        ),
        # comments operators
        (
            "comments is_empty",
            [{"field": "comments", "operator": "is_empty", "value": ""}],
        ),
        (
            "comments is_not_empty",
            [{"field": "comments", "operator": "is_not_empty", "value": ""}],
        ),
        # AND combinations
        (
            "number_of_messages > 3 AND duration > 500",
            [
                {"field": "number_of_messages", "operator": ">", "value": "3"},
                {"field": "duration", "operator": ">", "value": "500"},
            ],
        ),
        (
            'status = "active" AND tags contains "vip" AND feedback_scores.quality is_not_empty',
            [
                {"field": "status", "operator": "=", "value": "active", "type": "enum"},
                {"field": "tags", "operator": "contains", "value": "vip"},
                {
                    "field": "feedback_scores",
                    "key": "quality",
                    "operator": "is_not_empty",
                    "value": "",
                },
            ],
        ),
    ],
)
def test_trace_thread_oql__valid_filters(filter_string, expected):
    oql = OpikQueryLanguage.for_threads(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)

    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        ("name = test", r"Invalid value.*"),
        (
            'status contains "active"',
            r"Operator contains is not supported for field status.*",
        ),
        (
            'comments = "something"',
            r"Operator = is not supported for field comments.*",
        ),
        (
            'id = "test" OR id = "other"',
            r"Invalid filter string, OR is not currently supported",
        ),
        (
            'id = "test" extra_stuff',
            r"Invalid filter string, trailing characters.*",
        ),
        (
            # metadata is not a dictionary field in ThreadOQLConfig
            'metadata.key = "value"',
            r"Field metadata\.key is not supported.*",
        ),
    ],
)
def test_trace_thread_oql__invalid_filters(filter_string, error_pattern):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_threads(filter_string)


@pytest.mark.parametrize("filter_string", [None, ""])
def test_trace_thread_oql__empty_filter(filter_string):
    oql = OpikQueryLanguage.for_threads(filter_string)
    assert oql.parsed_filters is None


# ============================================================
# Dataset item OQL tests
# ============================================================


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        ('id = "item-123"', [{"field": "id", "operator": "=", "value": "item-123"}]),
        (
            'full_data contains "search_term"',
            [{"field": "full_data", "operator": "contains", "value": "search_term"}],
        ),
        (
            'source = "manual"',
            [{"field": "source", "operator": "=", "value": "manual"}],
        ),
        (
            'trace_id = "trace-456"',
            [{"field": "trace_id", "operator": "=", "value": "trace-456"}],
        ),
        (
            'span_id = "span-789"',
            [{"field": "span_id", "operator": "=", "value": "span-789"}],
        ),
        (
            'tags contains "important"',
            [{"field": "tags", "operator": "contains", "value": "important"}],
        ),
        (
            "tags is_empty",
            [{"field": "tags", "operator": "is_empty", "value": ""}],
        ),
        (
            "tags is_not_empty",
            [{"field": "tags", "operator": "is_not_empty", "value": ""}],
        ),
        (
            'created_by = "user@example.com"',
            [{"field": "created_by", "operator": "=", "value": "user@example.com"}],
        ),
        (
            'last_updated_by != "admin@example.com"',
            [
                {
                    "field": "last_updated_by",
                    "operator": "!=",
                    "value": "admin@example.com",
                }
            ],
        ),
        (
            "created_at > 1234567890",
            [{"field": "created_at", "operator": ">", "value": "1234567890"}],
        ),
        (
            "last_updated_at <= 9876543210",
            [{"field": "last_updated_at", "operator": "<=", "value": "9876543210"}],
        ),
        (
            'data.input = "test query"',
            [
                {
                    "field": "data",
                    "key": "input",
                    "operator": "=",
                    "value": "test query",
                }
            ],
        ),
        (
            'data.expected_output contains "answer"',
            [
                {
                    "field": "data",
                    "key": "expected_output",
                    "operator": "contains",
                    "value": "answer",
                }
            ],
        ),
        (
            'data."complex key" = "value"',
            [
                {
                    "field": "data",
                    "key": "complex key",
                    "operator": "=",
                    "value": "value",
                }
            ],
        ),
        (
            'data."Escaped ""Quote""" != "test"',
            [
                {
                    "field": "data",
                    "key": 'Escaped "Quote"',
                    "operator": "!=",
                    "value": "test",
                }
            ],
        ),
        (
            'id starts_with "item-" AND source = "manual"',
            [
                {"field": "id", "operator": "starts_with", "value": "item-"},
                {"field": "source", "operator": "=", "value": "manual"},
            ],
        ),
        (
            'data.input contains "query" AND data.expected_output contains "answer"',
            [
                {
                    "field": "data",
                    "key": "input",
                    "operator": "contains",
                    "value": "query",
                },
                {
                    "field": "data",
                    "key": "expected_output",
                    "operator": "contains",
                    "value": "answer",
                },
            ],
        ),
        (
            'tags contains "test" AND created_at > 1234567890 AND source = "api"',
            [
                {"field": "tags", "operator": "contains", "value": "test"},
                {"field": "created_at", "operator": ">", "value": "1234567890"},
                {"field": "source", "operator": "=", "value": "api"},
            ],
        ),
        (
            'full_data contains "important" AND tags is_not_empty',
            [
                {"field": "full_data", "operator": "contains", "value": "important"},
                {"field": "tags", "operator": "is_not_empty", "value": ""},
            ],
        ),
        (
            'data.category = "test" AND data.subcategory != "excluded"',
            [
                {
                    "field": "data",
                    "key": "category",
                    "operator": "=",
                    "value": "test",
                },
                {
                    "field": "data",
                    "key": "subcategory",
                    "operator": "!=",
                    "value": "excluded",
                },
            ],
        ),
    ],
)
def test_dataset_item_oql__valid_filters__happyflow(filter_string, expected):
    oql = OpikQueryLanguage.for_dataset_items(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)

    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        (
            'metadata.key = "value"',
            r"Field metadata\.key is not supported.*",
        ),
        (
            "feedback_scores.score > 0.5",
            r"Field feedback_scores\.score is not supported.*",
        ),
        (
            "created_at contains 123",
            r"Operator contains is not supported for field created_at.*",
        ),
        (
            "tags > 5",
            r"Operator > is not supported for field tags.*",
        ),
        (
            "data > 5",
            r"Operator > is not supported for field data.*",
        ),
        (
            'id = "test" OR source = "manual"',
            r"Invalid filter string, OR is not currently supported",
        ),
        (
            'source = "test" extra_stuff',
            r"Invalid filter string, trailing characters.*",
        ),
    ],
)
def test_dataset_item_oql__invalid_filters__raises_value_error(
    filter_string, error_pattern
):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_dataset_items(filter_string)


@pytest.mark.parametrize("filter_string", [None, ""])
def test_dataset_item_oql__empty_filter__returns_none(filter_string):
    oql = OpikQueryLanguage.for_dataset_items(filter_string)
    assert oql.parsed_filters is None


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        (
            'id != "1234"',
            [{"field": "id", "operator": "!=", "value": "1234"}],
        ),
        (
            'commit = "abc123"',
            [{"field": "commit", "operator": "=", "value": "abc123"}],
        ),
        (
            'version_number = "v3"',
            [{"field": "version_number", "operator": "=", "value": "v3"}],
        ),
        (
            'version_number != "v1"',
            [{"field": "version_number", "operator": "!=", "value": "v1"}],
        ),
        (
            'version_number ends_with "0"',
            [{"field": "version_number", "operator": "ends_with", "value": "0"}],
        ),
        (
            'template contains "hello"',
            [{"field": "template", "operator": "contains", "value": "hello"}],
        ),
        (
            'change_description not_contains "fix"',
            [
                {
                    "field": "change_description",
                    "operator": "not_contains",
                    "value": "fix",
                }
            ],
        ),
        (
            'metadata.environment >= "prod"',
            [
                {
                    "field": "metadata",
                    "key": "environment",
                    "operator": ">=",
                    "value": "prod",
                }
            ],
        ),
        (
            'type = "MUSTACHE"',
            [{"field": "type", "operator": "=", "value": "MUSTACHE"}],
        ),
        (
            'tags contains "production"',
            [{"field": "tags", "operator": "contains", "value": "production"}],
        ),
        (
            "created_at > 1234567890",
            [{"field": "created_at", "operator": ">", "value": "1234567890"}],
        ),
        (
            'created_by ends_with "user@example.com"',
            [
                {
                    "field": "created_by",
                    "operator": "ends_with",
                    "value": "user@example.com",
                }
            ],
        ),
        (
            'template starts_with "customer" AND tags contains "production"',
            [
                {"field": "template", "operator": "starts_with", "value": "customer"},
                {"field": "tags", "operator": "contains", "value": "production"},
            ],
        ),
    ],
)
def test_prompt_version_oql__valid_filters__happyflow(filter_string, expected):
    oql = OpikQueryLanguage.for_prompt_versions(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)

    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        (
            "tags > 5",
            r"Operator > is not supported for field tags.*",
        ),
        (
            'type contains "MUSTACHE"',
            r"Operator contains is not supported for field type.*",
        ),
        (
            'id = "test" OR commit = "abc"',
            r"Invalid filter string, OR is not currently supported",
        ),
        (
            'template = "test" extra_stuff',
            r"Invalid filter string, trailing characters.*",
        ),
        (
            'version_number > "v2"',
            r"Operator > is not supported for field version_number.*",
        ),
        (
            'version_number < "v2"',
            r"Operator < is not supported for field version_number.*",
        ),
        (
            'commit > "abc"',
            r"Operator > is not supported for field commit.*",
        ),
        (
            'id < "00000000"',
            r"Operator < is not supported for field id.*",
        ),
    ],
)
def test_prompt_version_oql__invalid_filters__raises_value_error(
    filter_string, error_pattern
):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_prompt_versions(filter_string)


@pytest.mark.parametrize("filter_string", [None, ""])
def test_prompt_version_oql__empty_filter__returns_none(filter_string):
    oql = OpikQueryLanguage.for_prompt_versions(filter_string)
    assert oql.parsed_filters is None


# ============================================================
# in / not_in operator tests
# ============================================================


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        (
            'environment in ("prod", "staging")',
            [{"field": "environment", "operator": "in", "value": "prod,staging"}],
        ),
        (
            'environment not_in ("debug")',
            [{"field": "environment", "operator": "not_in", "value": "debug"}],
        ),
        (
            'environment in ("a") AND input contains "hello"',
            [
                {"field": "environment", "operator": "in", "value": "a"},
                {"field": "input", "operator": "contains", "value": "hello"},
            ],
        ),
    ],
)
def test_trace_oql__in_not_in_operators__happyflow(filter_string, expected):
    oql = OpikQueryLanguage.for_traces(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)
    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, expected",
    [
        (
            'environment in ("prod", "staging")',
            [{"field": "environment", "operator": "in", "value": "prod,staging"}],
        ),
    ],
)
def test_span_oql__in_not_in_operators__happyflow(filter_string, expected):
    oql = OpikQueryLanguage.for_spans(filter_string)
    parsed = json.loads(oql.parsed_filters)
    assert len(parsed) == len(expected)
    for i, line in enumerate(expected):
        for key, value in line.items():
            assert parsed[i][key] == value


@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        (
            "environment in prod",
            r"Expected array value starting with '\('.*",
        ),
        (
            'environment in ("unterminated"',
            r"Unterminated array value, missing '\)'",
        ),
        (
            "environment in (unquoted)",
            r"Array elements must be quoted strings.*",
        ),
        (
            "environment in ()",
            r"Expected at least one item inside.*",
        ),
        (
            "environment not_in ()",
            r"Expected at least one item inside.*",
        ),
        # A comma inside a value would be split by the backend into
        # several values, silently matching the wrong traces.
        (
            'environment in ("a,b")',
            r'Array element values cannot contain commas \(got: "a,b"\).*',
        ),
        (
            'environment not_in ("staging", "b,c")',
            r'Array element values cannot contain commas \(got: "b,c"\).*',
        ),
    ],
)
def test_oql__in_operator__invalid_array_syntax(filter_string, error_pattern):
    with pytest.raises(ValueError, match=error_pattern):
        OpikQueryLanguage.for_traces(filter_string)


def test_span_oql__in_operator__comma_in_value_rejected():
    with pytest.raises(
        ValueError, match=r"Array element values cannot contain commas.*"
    ):
        OpikQueryLanguage.for_spans('environment in ("a,b")')


# ============================================================
# Cross-factory malformed-input coverage (shared parser path)
# ============================================================
# Baz review: incomplete-filter EOF guard lives in _parse_operator /
# _parse_value, shared by all public factories — not only for_traces.


@pytest.mark.parametrize(
    "factory",
    [
        OpikQueryLanguage.for_traces,
        OpikQueryLanguage.for_spans,
        OpikQueryLanguage.for_threads,
        OpikQueryLanguage.for_dataset_items,
        OpikQueryLanguage.for_prompt_versions,
    ],
)
@pytest.mark.parametrize(
    "filter_string, error_pattern",
    [
        # Ends after a valid field with no operator / value
        ("id", r"Incomplete filter string.*"),
        ("id =", r"Incomplete filter string.*"),
        # Unterminated double-quoted value (shared quote scanner)
        (
            'id = "hello',
            r'Missing closing quote for: "hello',
        ),
    ],
)
def test_oql_factories__incomplete_and_unterminated_inputs(
    factory, filter_string, error_pattern
):
    with pytest.raises(ValueError, match=error_pattern):
        factory(filter_string)


def test_malformed_queries_never_raise_anything_but_value_error():
    """Every parse failure is a ValueError, whatever the input looks like.

    The invalid-input table above pins the messages for the shapes a person is
    likely to type. This pins the weaker property across a wide sweep of inputs,
    which is how the trailing-separator case ("metadata.") turned up: it raised
    IndexError from inside the parser rather than reporting a bad filter.
    """
    import itertools

    alphabet = 'nam= ".0<>_ax'
    for length in range(1, 4):
        for combination in itertools.product(alphabet, repeat=length):
            query = "".join(combination)
            try:
                OpikQueryLanguage.for_traces(query)
            except ValueError:
                pass
            except (
                Exception
            ) as exception:  # pragma: no cover - the assertion reports it
                raise AssertionError(
                    f"{query!r} raised {type(exception).__name__}: {exception}"
                ) from exception
