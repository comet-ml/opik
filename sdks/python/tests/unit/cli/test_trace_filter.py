"""Unit tests for matches_trace_filter in exports/trace_filter.py."""

import sys
from types import ModuleType
from unittest.mock import MagicMock, patch

import pytest

from opik.cli.exports.trace_filter import matches_trace_filter


def _make_oql_module(mock_oql: MagicMock) -> ModuleType:
    """Return a fake opik.api_objects.opik_query_language module whose
    OpikQueryLanguage.for_traces() returns *mock_oql*."""
    mod = ModuleType("opik.api_objects.opik_query_language")
    cls = MagicMock()
    cls.for_traces.return_value = mock_oql
    mod.OpikQueryLanguage = cls  # type: ignore[attr-defined]
    return mod


class TestMatchesTraceFilter:
    def test_matches_trace_filter__date_time_gte__matches_trace_after_cutoff(self):
        """A trace whose created_at is after the cutoff must pass the filter."""
        trace = {
            "created_at": "2024-06-01T12:00:00+00:00",
        }

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'created_at >= "2024-01-01T00:00:00Z"')

        assert result is True

    def test_matches_trace_filter__date_time_gte__excludes_trace_before_cutoff(self):
        """A trace whose created_at is before the cutoff must be excluded."""
        trace = {
            "created_at": "2023-06-01T12:00:00+00:00",
        }

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'created_at >= "2024-01-01T00:00:00Z"')

        assert result is False

    def test_matches_trace_filter__invalid_filter__returns_true_with_warning(self):
        """An unparseable filter string must return True and log a warning."""
        import opik.cli.exports.trace_filter as trace_filter_module

        trace = {"name": "my-trace"}

        fake_mod = ModuleType("opik.api_objects.opik_query_language")
        cls = MagicMock()
        cls.for_traces.side_effect = ValueError("bad filter syntax")
        fake_mod.OpikQueryLanguage = cls  # type: ignore[attr-defined]

        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            with patch.object(trace_filter_module.logger, "warning") as mock_warn:
                result = matches_trace_filter(trace, "THIS IS NOT VALID OQL")

        assert result is True
        mock_warn.assert_called_once()
        # The warning message should contain both the filter string and the exception
        warning_args = mock_warn.call_args
        assert "bad filter syntax" in str(warning_args) or any(
            "bad filter syntax" in str(a) for a in warning_args.args
        )

    def test_matches_trace_filter__string_contains__happyflow(self):
        """A string 'contains' filter must match when the substring is present."""
        trace = {"name": "evaluation-run-42"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "contains",
                "value": "evaluation",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name contains "evaluation"')

        assert result is True

    def test_matches_trace_filter__no_expressions__returns_true(self):
        """When the filter parses to zero expressions every trace must pass."""
        trace = {"name": "any-trace"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = []

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, "")

        assert result is True

    # ------------------------------------------------------------------
    # number type
    # ------------------------------------------------------------------

    def test_matches_trace_filter__number_gte__matches(self):
        """A number >= filter must match when the field value satisfies it."""
        trace = {"usage": {"total_tokens": 500}}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "usage.total_tokens",
                "operator": ">=",
                "value": "100",
                "type": "number",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'usage.total_tokens >= "100"')

        assert result is True

    def test_matches_trace_filter__number_lt__excludes(self):
        """A number < filter must exclude a trace that doesn't satisfy it."""
        trace = {"usage": {"total_tokens": 50}}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "usage.total_tokens",
                "operator": "<",
                "value": "10",
                "type": "number",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'usage.total_tokens < "10"')

        assert result is False

    # ------------------------------------------------------------------
    # is_empty / is_not_empty
    # ------------------------------------------------------------------

    def test_matches_trace_filter__is_empty__none_field__matches(self):
        """is_empty must match when the field is absent / None."""
        trace = {}  # 'error' key is absent

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "error",
                "operator": "is_empty",
                "value": "",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, "error is_empty")

        assert result is True

    def test_matches_trace_filter__is_empty__non_empty_field__excludes(self):
        """is_empty must exclude when the field has a value."""
        trace = {"error": "something went wrong"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "error",
                "operator": "is_empty",
                "value": "",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, "error is_empty")

        assert result is False

    def test_matches_trace_filter__is_not_empty__non_empty_field__matches(self):
        """is_not_empty must match when the field is present and non-empty."""
        trace = {"name": "my-trace"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "is_not_empty",
                "value": "",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, "name is_not_empty")

        assert result is True

    def test_matches_trace_filter__is_not_empty__none_field__excludes(self):
        """is_not_empty must exclude when the field is absent."""
        trace = {}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "is_not_empty",
                "value": "",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, "name is_not_empty")

        assert result is False

    # ------------------------------------------------------------------
    # Additional string operators
    # ------------------------------------------------------------------

    def test_matches_trace_filter__string_not_contains__excludes(self):
        """not_contains must exclude when the substring is present."""
        trace = {"name": "evaluation-run-42"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "not_contains",
                "value": "evaluation",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name not_contains "evaluation"')

        assert result is False

    def test_matches_trace_filter__string_starts_with__matches(self):
        """starts_with must match when the field begins with the prefix."""
        trace = {"name": "evaluation-run-42"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "starts_with",
                "value": "evaluation",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name starts_with "evaluation"')

        assert result is True

    def test_matches_trace_filter__string_ends_with__matches(self):
        """ends_with must match when the field ends with the suffix."""
        trace = {"name": "evaluation-run-42"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "ends_with",
                "value": "42",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name ends_with "42"')

        assert result is True

    # ------------------------------------------------------------------
    # Nested / dotted field access
    # ------------------------------------------------------------------

    def test_matches_trace_filter__dotted_field__matches(self):
        """Dotted fields like 'usage.total_tokens' should be resolved correctly."""
        trace = {"usage": {"total_tokens": 200}}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "usage.total_tokens",
                "operator": "=",
                "value": "200",
                "type": "number",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'usage.total_tokens = "200"')

        assert result is True

    def test_matches_trace_filter__key_field_access__matches(self):
        """Expressions with a non-empty 'key' resolve via trace_dict[field][key]."""
        trace = {"metadata": {"env": "production"}}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "metadata",
                "operator": "=",
                "value": "production",
                "type": "string",
                "key": "env",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'metadata.env = "production"')

        assert result is True

    # ------------------------------------------------------------------
    # None field value → False
    # ------------------------------------------------------------------

    def test_matches_trace_filter__missing_field__returns_false(self):
        """When a non-empty-check expression references a missing field the trace must be excluded."""
        trace = {}  # 'name' is absent

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "=",
                "value": "something",
                "type": "string",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name = "something"')

        assert result is False

    # ------------------------------------------------------------------
    # Multiple expressions (AND semantics)
    # ------------------------------------------------------------------

    def test_matches_trace_filter__multiple_expressions__all_must_pass(self):
        """When two expressions are given both must be satisfied (AND logic)."""
        trace = {
            "name": "evaluation-run-42",
            "created_at": "2024-06-01T12:00:00+00:00",
        }

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "contains",
                "value": "evaluation",
                "type": "string",
                "key": "",
            },
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            },
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name contains "evaluation"')

        assert result is True

    def test_matches_trace_filter__multiple_expressions__first_fails__returns_false(
        self,
    ):
        """When the first of two expressions fails the trace must be excluded."""
        trace = {
            "name": "other-run",
            "created_at": "2024-06-01T12:00:00+00:00",
        }

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "name",
                "operator": "contains",
                "value": "evaluation",
                "type": "string",
                "key": "",
            },
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            },
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'name contains "evaluation"')

        assert result is False

    # ------------------------------------------------------------------
    # date_time: naive datetime field value (no tzinfo)
    # ------------------------------------------------------------------

    def test_matches_trace_filter__date_time_naive__treated_as_utc(self):
        """A naive datetime field value must be compared as UTC."""
        from datetime import datetime

        trace = {"created_at": datetime(2024, 6, 1, 12, 0, 0)}  # no tzinfo

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'created_at >= "2024-01-01T00:00:00Z"')

        assert result is True

    # ------------------------------------------------------------------
    # date_time: unparseable field value → result=False (not exception)
    # ------------------------------------------------------------------

    def test_matches_trace_filter__date_time_unparseable_value__returns_false(self):
        """An unparseable date_time field value must exclude the trace, not raise."""
        trace = {"created_at": "not-a-date"}

        mock_oql = MagicMock()
        mock_oql.get_filter_expressions.return_value = [
            {
                "field": "created_at",
                "operator": ">=",
                "value": "2024-01-01T00:00:00+00:00",
                "type": "date_time",
                "key": "",
            }
        ]

        fake_mod = _make_oql_module(mock_oql)
        with patch.dict(
            sys.modules, {"opik.api_objects.opik_query_language": fake_mod}
        ):
            result = matches_trace_filter(trace, 'created_at >= "2024-01-01T00:00:00Z"')

        assert result is False


class TestMatchesTraceFilterFeedbackScores:
    """Feedback scores on a fetched trace are a list of score objects, not a dict."""

    @pytest.mark.parametrize(
        "filter_string, expected",
        [
            pytest.param("feedback_scores.accuracy > 0.5", True, id="gt__matches"),
            pytest.param("feedback_scores.accuracy < 0.5", False, id="lt__excludes"),
            pytest.param(
                "feedback_scores.relevance > 9", True, id="compared_as_number__matches"
            ),
            pytest.param(
                "feedback_scores.accuracy is_not_empty",
                True,
                id="is_not_empty__matches",
            ),
            pytest.param(
                "feedback_scores.accuracy is_empty", False, id="is_empty__excludes"
            ),
            pytest.param(
                "feedback_scores.missing is_empty", True, id="missing_is_empty__matches"
            ),
            pytest.param(
                "feedback_scores.Accuracy > 0.5", True, id="name_in_other_case__matches"
            ),
            pytest.param(
                "feedback_scores.Accuracy is_empty",
                False,
                id="name_in_other_case__is_empty__excludes",
            ),
        ],
    )
    def test_matches_trace_filter__feedback_score(self, filter_string, expected):
        trace = {
            "name": "run",
            "feedback_scores": [
                {"name": "accuracy", "value": 0.9, "source": "sdk"},
                {"name": "relevance", "value": 10.0, "source": "sdk"},
            ],
        }

        assert matches_trace_filter(trace, filter_string) is expected


class TestMatchesTraceFilterBackendSemantics:
    """The client-side filter must match the traces the backend would match."""

    @pytest.mark.parametrize(
        "filter_string, expected",
        [
            pytest.param('tags = "prod"', True, id="list_equal__has_tag"),
            pytest.param('tags = "Prod"', False, id="list_equal__case_sensitive"),
            pytest.param('tags = "experiment"', False, id="list_equal__no_partial"),
            pytest.param('tags != "prod"', False, id="list_not_equal__has_tag"),
            pytest.param('tags != "staging"', True, id="list_not_equal__no_tag"),
            pytest.param(
                'tags contains "experiment"', True, id="list_contains__any_tag_icase"
            ),
            pytest.param('tags contains "\'"', False, id="list_contains__no_repr"),
            pytest.param('tags contains ","', False, id="list_contains__no_join"),
            pytest.param(
                'tags not_contains "experiment"', False, id="list_not_contains__match"
            ),
            pytest.param(
                'tags not_contains "staging"', True, id="list_not_contains__no_match"
            ),
            pytest.param('name = "chatbot run"', True, id="string_equal__icase"),
            pytest.param('name != "chatbot run"', False, id="string_not_equal__icase"),
            pytest.param('name contains "CHATBOT"', True, id="string_contains__icase"),
            pytest.param('name starts_with "chat"', True, id="starts_with__icase"),
            pytest.param('name ends_with "RUN"', True, id="ends_with__icase"),
            pytest.param('metadata.model = "gpt-4o"', True, id="dict_equal__icase"),
            pytest.param('metadata.model contains "gpt"', True, id="dict_contains"),
            pytest.param('id = "ABC-123"', False, id="id_equal__case_sensitive"),
            pytest.param('thread_id = "thread-1"', False, id="thread_id__exact"),
            pytest.param('thread_id = "Thread-1"', True, id="thread_id__exact_match"),
            pytest.param(
                'environment = "Production"', True, id="enum_equal__exact_match"
            ),
            pytest.param(
                'environment = "production"', False, id="enum_equal__case_sensitive"
            ),
            pytest.param(
                'environment != "production"', True, id="enum_not_equal__case_sensitive"
            ),
            pytest.param(
                'environment in ("production")', False, id="enum_in__case_sensitive"
            ),
            pytest.param('start_time > "2026-11-30"', True, id="date_only__gt"),
            pytest.param('start_time < "2026-11-30"', False, id="date_only__lt"),
            pytest.param(
                'start_time > "2026-12-01T09:00:00"', True, id="naive_value__utc"
            ),
            pytest.param(
                'start_time > "2026-12-01T11:00:00"', False, id="naive_value__utc_after"
            ),
            pytest.param(
                'end_time > "2026-12-01T10:00:00Z"', True, id="naive_trace_string__utc"
            ),
        ],
    )
    def test_matches_trace_filter__backend_semantics(self, filter_string, expected):
        from datetime import datetime, timezone

        trace = {
            "id": "abc-123",
            "name": "Chatbot Run",
            "tags": ["prod", "Experiment-A"],
            "metadata": {"model": "GPT-4o"},
            "thread_id": "Thread-1",
            "environment": "Production",
            "start_time": datetime(2026, 12, 1, 10, 0, tzinfo=timezone.utc),
            "end_time": "2026-12-01T10:30:00",
        }

        assert matches_trace_filter(trace, filter_string) is expected

    @pytest.mark.parametrize("tags", [None, []], ids=["none", "empty"])
    @pytest.mark.parametrize(
        "filter_string, expected",
        [
            pytest.param('tags = "prod"', False, id="equal"),
            pytest.param('tags != "prod"', True, id="not_equal"),
            pytest.param('tags contains "prod"', False, id="contains"),
            pytest.param('tags not_contains "prod"', True, id="not_contains"),
        ],
    )
    def test_matches_trace_filter__no_tags__treated_as_empty_list(
        self, tags, filter_string, expected
    ):
        trace = {"id": "abc-123", "tags": tags}

        assert matches_trace_filter(trace, filter_string) is expected
