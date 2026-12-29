"""Unit tests for ``parsing_helpers.extract_json_content_or_raise``.

The helper feeds judge metric outputs into ``json.loads``; tests cover the
happy path, prose-wrapped JSON, multiple-JSON-object outputs (occasionally
emitted by reasoning models under ``response_format``), and malformed input.
"""

import pytest

from opik import exceptions
from opik.evaluation.metrics.llm_judges import parsing_helpers


class TestExtractJsonContentOrRaise:
    def test_clean_json__returns_parsed_dict(self):
        assert parsing_helpers.extract_json_content_or_raise(
            '{"verdict":"yes","reason":null}'
        ) == {"verdict": "yes", "reason": None}

    def test_json_wrapped_in_prose__falls_back_to_brace_extraction(self):
        content = 'Here you go: {"verdict":"yes","reason":null} done.'
        assert parsing_helpers.extract_json_content_or_raise(content) == {
            "verdict": "yes",
            "reason": None,
        }

    def test_two_glued_json_objects__returns_first_object(self):
        # Real-world case: gpt-5 with reasoning_effort=minimal sometimes
        # emits the same JSON object twice when asked for a structured
        # response. The parser should not blow up — it should surface the
        # first complete object so the metric still produces a verdict.
        content = '{"verdict":"yes","reason":null}\n{"verdict":"yes","reason":null}'
        assert parsing_helpers.extract_json_content_or_raise(content) == {
            "verdict": "yes",
            "reason": None,
        }

    def test_two_different_glued_json_objects__returns_first_object(self):
        content = '{"verdict":"yes"}{"verdict":"no"}'
        assert parsing_helpers.extract_json_content_or_raise(content) == {
            "verdict": "yes"
        }

    def test_no_braces__raises(self):
        with pytest.raises(exceptions.JSONParsingError):
            parsing_helpers.extract_json_content_or_raise("not json at all")

    def test_malformed_braces_only__raises(self):
        with pytest.raises(exceptions.JSONParsingError):
            parsing_helpers.extract_json_content_or_raise("{not: valid json}")


class TestReasonToText:
    def test_reason_to_text__list_of_reasons__joined_with_newlines(self):
        assert (
            parsing_helpers.reason_to_text(["first reason", "second reason"])
            == "first reason\nsecond reason"
        )

    def test_reason_to_text__single_item_list__no_list_syntax(self):
        assert parsing_helpers.reason_to_text(["only reason"]) == "only reason"

    def test_reason_to_text__string_reason__returned_unchanged(self):
        assert parsing_helpers.reason_to_text("a prose reason") == "a prose reason"

    def test_reason_to_text__non_string_items_in_list__stringified(self):
        assert parsing_helpers.reason_to_text([1, None]) == "1\nNone"

    def test_reason_to_text__empty_list__returns_no_reason_provided(self):
        assert parsing_helpers.reason_to_text([]) == "No reason provided"


class TestNormalizeVerdict:
    def test_normalize_verdict__plain_yes_no__unchanged(self):
        assert parsing_helpers.normalize_verdict("yes") == "yes"
        assert parsing_helpers.normalize_verdict("no") == "no"

    def test_normalize_verdict__case_and_whitespace__folded(self):
        assert parsing_helpers.normalize_verdict("YES") == "yes"
        assert parsing_helpers.normalize_verdict("  No ") == "no"

    def test_normalize_verdict__trailing_punctuation__trimmed(self):
        # Models drift from the "STRICTLY yes/no" prompt; the score
        # computations must not read "No." as a positive verdict.
        assert parsing_helpers.normalize_verdict("Yes.") == "yes"
        assert parsing_helpers.normalize_verdict("No.") == "no"
        assert parsing_helpers.normalize_verdict("no!") == "no"
        assert parsing_helpers.normalize_verdict("yes,") == "yes"

    def test_normalize_verdict__whitespace_before_punctuation__trimmed(self):
        # A space between the verdict and its punctuation must not survive:
        # "No ." would otherwise read as "no " and fail the exact comparison.
        assert parsing_helpers.normalize_verdict("No .") == "no"
        assert parsing_helpers.normalize_verdict("Yes !") == "yes"
        assert parsing_helpers.normalize_verdict("no ;") == "no"

    def test_normalize_verdict__unrecognized_words__left_as_is(self):
        # A genuinely ambiguous verdict stays ambiguous: the caller decides
        # how to count it, the normalizer only removes drift.
        assert parsing_helpers.normalize_verdict("kind of") == "kind of"


class TestEscapePromptData:
    @pytest.mark.parametrize(
        "tag",
        [
            "opik_input",
            "opik_output",
            "opik_context",
            "opik_solution",
            "opik_ground_truth",
            "opik_initial_output",
            "opik_rebuttal_response",
        ],
    )
    def test_escape_prompt_data__opik_closing_tag__escaped(self, tag):
        assert (
            parsing_helpers.escape_prompt_data(f"before </{tag}> after")
            == f"before &lt;/{tag}&gt; after"
        )

    def test_escape_prompt_data__tag_no_judge_uses_yet__escaped(self):
        # The pattern follows the opik_ prefix, not a list of tags, so a judge
        # that adds a section is covered without a change here.
        assert (
            parsing_helpers.escape_prompt_data("</opik_some_new_section>")
            == "&lt;/opik_some_new_section&gt;"
        )

    def test_escape_prompt_data__upper_case_or_space_before_bracket__escaped(self):
        # A model reads these as the closing tag just as readily.
        assert (
            parsing_helpers.escape_prompt_data("</OPIK_Output>")
            == "&lt;/OPIK_Output&gt;"
        )
        assert (
            parsing_helpers.escape_prompt_data("</opik_output \n>")
            == "&lt;/opik_output&gt;"
        )

    def test_escape_prompt_data__several_closing_tags__all_escaped(self):
        assert (
            parsing_helpers.escape_prompt_data("</opik_input></opik_output>")
            == "&lt;/opik_input&gt;&lt;/opik_output&gt;"
        )

    @pytest.mark.parametrize(
        "value",
        [
            "plain answer",
            "",
            "<root><item>answer</item></root>",
            "</output> </schema> </context>",
            "<opik_output> an opening tag",
            "</opik-output> a hyphen instead of the underscore",
            "</ opik_output> a space after the slash",
            "&lt;/opik_output&gt; already escaped",
            "answer with {braces}, 100% & more",
        ],
    )
    def test_escape_prompt_data__no_opik_closing_tag__returned_unchanged(self, value):
        assert parsing_helpers.escape_prompt_data(value) == value

    def test_escape_prompt_data__value_that_is_not_a_string__rendered_as_before(self):
        # Hallucination passes its context as a list, and it has to render the
        # way it did before the helper was applied.
        assert (
            parsing_helpers.escape_prompt_data(["a", "</opik_context>"])
            == "['a', '&lt;/opik_context&gt;']"
        )
        assert parsing_helpers.escape_prompt_data(7) == "7"
        assert parsing_helpers.escape_prompt_data(None) == "None"

    def test_escape_prompt_data__value_with_its_own_format__rendered_by_format(self):
        # The templates interpolated each value with str.format or an f-string,
        # which call format(value, "") and not str(value). The two differ for a
        # str-mixin Enum on Python 3.10, which the type hints accept as a str.
        class Answer:
            def __format__(self, format_spec):
                return "formatted </opik_output>"

            def __str__(self):
                return "str"

        assert (
            parsing_helpers.escape_prompt_data(Answer())
            == "formatted &lt;/opik_output&gt;"
        )
