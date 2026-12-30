import math
from types import SimpleNamespace

from opik import logging_messages, exceptions
from opik.evaluation.metrics.llm_judges.g_eval import parser
from opik.evaluation.metrics.llm_judges.g_eval.metric import GEval
import pytest


def test_g_eval__parse_model_output_string__score_out_of_range__MetricComputationErrorRaised():
    invalid_model_output = (
        '{"g_eval_score": 1.8, "reason": "Score exceeds valid range."}'  # Score > 1.0
    )

    with pytest.raises(
        exceptions.MetricComputationError,
        match=logging_messages.GEVAL_SCORE_CALC_FAILED,
    ):
        parser.parse_model_output_string(
            content=invalid_model_output,
            metric_name="g_eval",
        )


# --- deterministic logprob stubs -------------------------------------------
# Shape mirrors what parse_litellm_model_output normalises via _to_dict.


def _entry(token, logprob, top=None):
    return {
        "token": token,
        "logprob": logprob,
        "top_logprobs": top
        if top is not None
        else [{"token": token, "logprob": logprob}],
    }


def _response(content, entries):
    return SimpleNamespace(
        choices=[
            SimpleNamespace(
                message={"content": content},
                logprobs={"content": entries},
            )
        ]
    )


def test_two_digit_score_split_across_tokens_scores_near_one():
    # {"score":10} tokenizes as {" score ": "1" "0" ...}; the score is 10 but
    # position 3 only sees the first digit "1", so the weighted average of
    # digit candidates lands near 0.1 instead of ~0.85. First-token
    # alternatives 0 and 2 are complete scores; pairing 2 with the 0 that
    # followed 1 would invent 20 and drop that mass, inflating the mean.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "1",
            -0.05,
            top=[
                {"token": "1", "logprob": -0.05},
                {"token": "0", "logprob": -2.30},
                {"token": "2", "logprob": -2.40},
            ],
        ),
        _entry(
            "0",
            -0.02,
            top=[{"token": "0", "logprob": -0.02}, {"token": "1", "logprob": -3.00}],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"excellent"', -0.01),
        _entry("}", -0.01),
    ]
    result = parser.parse_litellm_model_output(
        _response('{"score":10, "reason": "excellent"}', entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == pytest.approx(0.8461476526522642, abs=1e-9), (
        f"score 10 parsed as {result.value}"
    )


def test_leading_space_score_token_is_scored_not_rejected():
    # {"score": 0} tokenizes the space into the score token (" 0"); the
    # candidate filter rejects every candidate (none isdecimal) and the
    # chosen-token fallback raises on " 0" as well.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            " 0",
            -0.02,
            top=[
                {"token": " 0", "logprob": -0.02},
                {"token": " 1", "logprob": -2.00},
                {"token": " 10", "logprob": -2.50},
            ],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"none"', -0.01),
        _entry("}", -0.01),
    ]
    result = parser.parse_litellm_model_output(
        _response('{"score": 0, "reason": "none"}', entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert 0.0 < result.value < 0.09, f"unexpected value {result.value}"


def test_punctuation_carrying_split_digits_degrade_to_text_path(capture_log_debug):
    # {"score":10} split as "1" + "0,": no candidate passes the decimal
    # filter, so there is no probability mass. The parser must degrade to
    # the text path (score 1.0) instead of raising on a parseable response.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry("1", -0.05, top=[{"token": "1,", "logprob": -0.05}]),
        _entry("0,", -0.02, top=[{"token": "0,", "logprob": -0.02}]),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"ok"', -0.01),
        _entry("}", -0.01),
    ]
    result = parser.parse_litellm_model_output(
        _response('{"score":10, "reason": "ok"}', entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == 1.0
    assert result.reason == "ok"
    # The degradation must stay observable: this branch found the score key, so
    # a silent fallback reads the same as a provider that returns no logprobs.
    assert "carried no probability mass" in capture_log_debug.text
    assert "'g_eval'" in capture_log_debug.text


def test_single_digit_score_at_position_three_unchanged():
    # Control: the no-space, single-digit case must keep today's exact value.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"ok"', -0.01),
        _entry("}", -0.01),
    ]
    result = parser.parse_litellm_model_output(
        _response('{"score":7, "reason": "ok"}', entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert 0.60 < result.value < 0.65


def test_duplicate_score_keys_last_wins_like_the_text_path():
    # json.loads (and therefore the no-logprob text path) resolves
    # duplicate "score" keys to the LAST one. The token-stream locator
    # must mirror that: a first-occurrence scan scores from the first,
    # stale key instead.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry(
            "9",
            -0.5,
            top=[{"token": "9", "logprob": -0.01}, {"token": "5", "logprob": -3.00}],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"score', -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.00}],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"ok"', -0.01),
        _entry("}", -0.01),
    ]
    content = '{"score": 9, "score": 7, "reason": "ok"}'
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    # Exact weighted value of the second key's candidates (7 @ -0.1,
    # 1 @ -2.0): (7*e^-0.1 + e^-2)/(e^-0.1 + e^-2)/10. A first-match locator
    # scores the stale "9" key instead (0.88084...) and fails here.
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"scored from the stale key: {result.value}"
    )


def test_escaped_quote_echo_is_not_a_matchable_key():
    # Control: a rubric quote inside the reason has escaped quotes, so
    # the literal "score": n there can never match the key regex -- the
    # locator stays on the real key. Guards against a looser rewrite
    # that would scan bare text.
    entries = [
        _entry('{"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(' "the rubric said \\"', -0.01),
        _entry("score", -0.01),
        _entry('\\": ', -0.01),
        _entry(
            "9",
            -0.5,
            top=[{"token": "9", "logprob": -0.01}, {"token": "5", "logprob": -3.00}],
        ),
        _entry(' here", ', -0.01),
        _entry('"score', -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.00}],
        ),
        _entry("}", -0.01),
    ]
    content = '{"reason": "the rubric said \\"score\\": 9 here", "score": 7}'
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    # Same distribution as the duplicate-key test pins the locator on the
    # real key; see the derivation there.
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"unexpected value {result.value}"
    )


def test_nested_score_key_does_not_capture_the_located_token():
    # A per-criterion breakdown object carries its own "score". It comes later
    # in the stream than the top-level key, so a purely positional scan locates
    # the nested digits and weights the average from them -- while json.loads,
    # and therefore the text path, read the top-level 7. Before the value check
    # this scored 0.27397830512740046 (the nested 3's distribution).
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(", ", -0.01),
        _entry('"reason', -0.01),
        _entry('": ', -0.01),
        _entry('"ok"', -0.01),
        _entry(", ", -0.01),
        _entry('"breakdown"', -0.01),
        _entry(": {", -0.01),
        _entry('"score"', -0.01),
        _entry(": ", -0.01),
        _entry(
            "3",
            -0.1,
            top=[{"token": "3", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry("}}", -0.01),
    ]
    content = '{"score":7, "reason": "ok", "breakdown": {"score":3}}'
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    # Same derivation as the duplicate-key test: the top-level key's
    # candidates are 7 @ -0.1 and 1 @ -2.0.
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"scored from the nested key: {result.value}"
    )


def test_nested_score_key_with_the_same_value_does_not_win_the_locator():
    # The previous test differs in value, so comparing against the parsed
    # score is enough to reject the nested key. A breakdown whose criteria all
    # agree with the total restates the same digit, so value agreement holds
    # for both positions and only depth identifies the top-level one. Here the
    # two tokens carry different distributions, so the wrong position yields a
    # plausible score that matches neither `main` nor the text path: measured
    # on `0e48cce` this returned 0.7809998433984686 (the nested distribution)
    # where `main` returns 0.6219349153822014.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(", ", -0.01),
        _entry('"reason', -0.01),
        _entry('": ', -0.01),
        _entry('"ok"', -0.01),
        _entry(", ", -0.01),
        _entry('"breakdown"', -0.01),
        _entry(": {", -0.01),
        _entry('"score"', -0.01),
        _entry(": ", -0.01),
        _entry(
            "7",
            -0.05,
            top=[{"token": "7", "logprob": -1.5}, {"token": "8", "logprob": -0.05}],
        ),
        _entry("}}", -0.01),
    ]
    content = '{"score":7, "reason": "ok", "breakdown": {"score":7}}'
    assert parser._locate_score_entries(entries) == [3]
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"weighted from the nested key's tokens: {result.value}"
    )


def test_unparseable_reconstruction_keeps_the_positional_match():
    # A partial token stream reconstructs to text that is not valid JSON, so
    # there is no parsed value to agree with. That must not turn a locatable
    # score into a failed metric.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(", ", -0.01),
    ]
    content = '{"score":7, "reason": "ok"}'
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"unexpected value {result.value}"
    )


def test_unparseable_reconstruction_still_resolves_duplicate_keys_last():
    # The test above carries a single score key, so it cannot tell a
    # first-match locator from a last-match one. Here the stream stops
    # mid-object, so there is no parsed value to agree with and the positional
    # default is the only rule left standing; it has to keep picking the last
    # key, as json.loads does for duplicate keys. A matches[0] locator scores
    # the stale 9 instead.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('": ', -0.01),
        _entry(
            "9",
            -0.1,
            top=[{"token": "9", "logprob": -0.1}, {"token": "5", "logprob": -3.0}],
        ),
        _entry(', "score": ', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
    ]
    content = '{"score": 7, "reason": "ok"}'
    assert parser._locate_score_entries(entries) == [5]
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"scored from the stale key: {result.value}"
    )


def test_braces_inside_a_string_do_not_shift_the_score_depth():
    # A reason that mentions braces is prose, but counting `{` and `}`
    # characters reads it as structure: the `}}}` here leaves the top-level key
    # at depth 1 and the nested one at depth 0, so the shallowest agreeing match
    # is the wrong one. Measured on `670fdd61e` this located index 13 and scored
    # 0.7809998433984686, where `main` and the text path both read the top-level
    # 7 as 0.6219349153822014.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(", ", -0.01),
        _entry('"reason', -0.01),
        _entry('": ', -0.01),
        _entry('"returns }}} here"', -0.01),
        _entry(", ", -0.01),
        _entry('"breakdown"', -0.01),
        _entry(": {", -0.01),
        _entry('"score"', -0.01),
        _entry(": ", -0.01),
        _entry(
            "7",
            -0.05,
            top=[{"token": "7", "logprob": -1.5}, {"token": "8", "logprob": -0.05}],
        ),
        _entry("}}", -0.01),
    ]
    content = '{"score":7, "reason": "returns }}} here", "breakdown": {"score": 7}}'
    assert parser._locate_score_entries(entries) == [3]
    result = parser.parse_litellm_model_output(
        _response(content, entries),
        name="g_eval",
        log_probs_supported=True,
    )
    assert result.value == pytest.approx(0.6219349153822014, abs=1e-9), (
        f"weighted from the nested key's tokens: {result.value}"
    )


def test_score_only_nested_falls_back_instead_of_scoring_from_it():
    # A response whose only "score" sits inside a breakdown has no top-level
    # score, so json.loads and the text path both fail on it. Scoring from the
    # nested key would make the same response succeed or fail purely on whether
    # the provider returned logprobs. Measured on `670fdd61e` this located index
    # 9 and scored 0.6219349153822014; `main` raises.
    entries = [
        _entry('{"', -0.01),
        _entry("reason", -0.01),
        _entry('": ', -0.01),
        _entry('"ok"', -0.01),
        _entry(", ", -0.01),
        _entry('"breakdown"', -0.01),
        _entry(": {", -0.01),
        _entry('"score"', -0.01),
        _entry(": ", -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry("}}", -0.01),
    ]
    content = '{"reason": "ok", "breakdown": {"score": 7}}'
    assert parser._locate_score_entries(entries) is None
    with pytest.raises(
        exceptions.MetricComputationError,
        match=logging_messages.GEVAL_SCORE_CALC_FAILED,
    ):
        parser.parse_litellm_model_output(
            _response(content, entries),
            name="g_eval",
            log_probs_supported=True,
        )


def test_walk_stops_at_the_first_object_close():
    # Trailing prose that carries a second object must not move the span, so the
    # walk ends when the first object closes rather than at the end of the text.
    # Measured on `670fdd61e` this located index 9, the second object's digits.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry("} and {", -0.01),
        _entry('"score', -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry(
            "3",
            -0.1,
            top=[{"token": "3", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry("}", -0.01),
    ]
    assert parser._locate_score_entries(entries) == [4]


# --- provider-shaped GEval coverage ----------------------------------------
# The tests above call parse_litellm_model_output directly with hand-built
# token dicts. These go through the public GEval.score LiteLLM branch with
# a provider-shaped raw response, so an incorrectly bounded result on the
# real path cannot pass unnoticed.


def _provider_response(content, entries):
    """Provider-shaped raw LiteLLM response: a dict-style choice carrying the
    message content plus the logprobs token stream, as yielded by
    get_provider_response on the LiteLLM branch."""
    return SimpleNamespace(
        choices=[{"message": {"content": content}, "logprobs": {"content": entries}}]
    )


def _geval_on_stubbed_provider(monkeypatch, content, entries, logprobs=True):
    """GEval wired to a stubbed LiteLLM provider: chain-of-thought generation
    is stubbed, and the scoring call gets the given content, as a
    provider-shaped response with logprobs or as a plain chat completion
    without. Returns (metric, captured_provider_kwargs)."""
    metric = GEval(
        task_introduction="provider-path split-score intro",
        evaluation_criteria="provider-path split-score criteria",
        model="gpt-4o",
        track=False,
    )
    # The subject here is the logprob parser branch, not model capability
    # detection (covered by test_geval_passes_logprobs_only_when_supported).
    metric._log_probs_supported = logprobs

    def fake_generate_chat_completion(messages, response_format=None):
        # Only the scoring call asks for a response format.
        if response_format is None:
            return {"content": "stub chain of thought"}
        return {"content": content}

    async def fake_agenerate_chat_completion(messages, response_format=None):
        return fake_generate_chat_completion(messages, response_format)

    monkeypatch.setattr(
        metric._model, "generate_chat_completion", fake_generate_chat_completion
    )
    monkeypatch.setattr(
        metric._model, "agenerate_chat_completion", fake_agenerate_chat_completion
    )
    captured = {}

    # Stubbed on the model, so the real get_provider_response still wraps the
    # errors raised while its response is parsed.
    def fake_generate_provider_response(messages, **kwargs):
        captured.update(kwargs)
        return _provider_response(content, entries)

    async def fake_agenerate_provider_response(messages, **kwargs):
        return fake_generate_provider_response(messages, **kwargs)

    monkeypatch.setattr(
        metric._model, "generate_provider_response", fake_generate_provider_response
    )
    monkeypatch.setattr(
        metric._model, "agenerate_provider_response", fake_agenerate_provider_response
    )
    return metric, captured


# Shared fixtures for the provider-shaped GEval tests below: the split-score
# and folded-whitespace token streams, each paired with the content they
# decode to and the exact value the shared synchronous parser yields.
_SPLIT_SCORE_ENTRIES = [
    _entry('{"', -0.01),
    _entry("score", -0.01),
    _entry('":', -0.01),
    _entry(
        "1",
        -0.05,
        top=[
            {"token": "1", "logprob": -0.05},
            {"token": "0", "logprob": -2.30},
            {"token": "2", "logprob": -2.40},
        ],
    ),
    _entry(
        "0",
        -0.02,
        top=[{"token": "0", "logprob": -0.02}, {"token": "1", "logprob": -3.00}],
    ),
    _entry(",", -0.01),
    _entry('"reason"', -0.01),
    _entry('":', -0.01),
    _entry(" ", -0.01),
    _entry('"excellent"', -0.01),
    _entry("}", -0.01),
]

_FOLDED_WHITESPACE_ENTRIES = [
    _entry('{"', -0.01),
    _entry("score", -0.01),
    _entry('":', -0.01),
    _entry(
        " 0",
        -0.02,
        top=[
            {"token": " 0", "logprob": -0.02},
            {"token": " 1", "logprob": -2.00},
            {"token": " 10", "logprob": -2.50},
        ],
    ),
    _entry(",", -0.01),
    _entry('"reason"', -0.01),
    _entry('":', -0.01),
    _entry(" ", -0.01),
    _entry('"none"', -0.01),
    _entry("}", -0.01),
]

_PROVIDER_CASES = [
    (
        _SPLIT_SCORE_ENTRIES,
        '{"score":10, "reason": "excellent"}',
        0.8461476526522642,
        "excellent",
    ),
    (
        _FOLDED_WHITESPACE_ENTRIES,
        '{"score": 0, "reason": "none"}',
        0.07984052568223204,
        "none",
    ),
]


@pytest.mark.parametrize(
    "entries, content, expected_value, expected_reason", _PROVIDER_CASES
)
def test_geval_litellm_path_scores_end_to_end(
    monkeypatch, entries, content, expected_value, expected_reason
):
    # The split-score case ({"score":10} across "1" + "0") must score from both
    # digits end to end: a legacy fixed-offset read of entries[3] alone
    # averages to ~0.099. First-token alternatives are complete scores, so
    # the mean is ~0.846 rather than ~0.90 from pairing 2 with the trailing 0
    # into an out-of-range 20. The folded-whitespace twin (the space after
    # the colon folds into the score token, " 0") must score instead of
    # raising on a perfectly parseable response.
    metric, captured = _geval_on_stubbed_provider(monkeypatch, content, entries)

    result = metric.score("any input")

    assert captured["logprobs"] is True
    assert captured["top_logprobs"] == 20
    assert result.value == pytest.approx(expected_value, abs=1e-9)
    assert result.reason == expected_reason


# --- async provider-shaped GEval coverage ------------------------------------
# GEval.ascore goes through aget_provider_response (an independent call site)
# into the same synchronous parser, so the sync test above cannot catch an
# async-only regression. Expectations mirror the sync cases exactly: identical
# entries/content through the shared parser must yield identical values.


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "entries, content, expected_value, expected_reason", _PROVIDER_CASES
)
async def test_geval_litellm_path_scores_end_to_end_async(
    monkeypatch, entries, content, expected_value, expected_reason
):
    # Async twin of test_geval_litellm_path_scores_end_to_end.
    metric, captured = _geval_on_stubbed_provider(monkeypatch, content, entries)

    result = await metric.ascore("any input")

    assert captured["logprobs"] is True
    assert captured["top_logprobs"] == 20
    assert result.value == pytest.approx(expected_value, abs=1e-9)
    assert result.reason == expected_reason


# --- reason read on the logprob path ------------------------------------------
# The logprob branch computes the score from the token stream, then reads the
# reason from the message content. That read must accept the same wrappers as
# the text path (code fence, leading prose), otherwise a score that was already
# computed is discarded and the metric fails.


def _score_seven_entries(prefix_tokens, suffix_tokens):
    return [
        *(_entry(token, -0.01) for token in prefix_tokens),
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            "7",
            -0.1,
            top=[{"token": "7", "logprob": -0.1}, {"token": "1", "logprob": -2.0}],
        ),
        _entry(",", -0.01),
        _entry(" ", -0.01),
        _entry('"', -0.01),
        _entry("reason", -0.01),
        _entry('":', -0.01),
        _entry(" ", -0.01),
        _entry('"ok"', -0.01),
        _entry("}", -0.01),
        *(_entry(token, -0.01) for token in suffix_tokens),
    ]


@pytest.mark.parametrize(
    "content, prefix_tokens, suffix_tokens",
    [
        (
            '```json\n{"score":7, "reason": "ok"}\n```',
            ["```", "json", "\n"],
            ["\n", "```"],
        ),
        (
            'Here is my evaluation:\n{"score":7, "reason": "ok"}',
            ["Here", " is", " my", " evaluation", ":\n"],
            [],
        ),
    ],
    ids=["code_fence", "leading_prose"],
)
def test_parser__logprob_path_with_code_fence_or_leading_prose__reason_read_like_text_path(
    content, prefix_tokens, suffix_tokens
):
    bare = parser.parse_litellm_model_output(
        _response('{"score":7, "reason": "ok"}', _score_seven_entries([], [])),
        name="g_eval",
        log_probs_supported=True,
    )

    wrapped = parser.parse_litellm_model_output(
        _response(content, _score_seven_entries(prefix_tokens, suffix_tokens)),
        name="g_eval",
        log_probs_supported=True,
    )

    # The weighted logprob score, not the text-path score of 0.7.
    assert bare.value == pytest.approx(0.6219349153822014, abs=1e-12)
    assert wrapped.value == pytest.approx(bare.value, abs=1e-12)
    assert wrapped.reason == "ok"
    text_path = parser.parse_litellm_model_output(
        _response(content, _score_seven_entries(prefix_tokens, suffix_tokens)),
        name="g_eval",
        log_probs_supported=False,
    )
    assert wrapped.reason == text_path.reason


def test_parser__logprob_path_boolean_score_with_digit_alternatives__raises():
    # {"score": true, ...} has no digits after "score", so the parser falls
    # back to the fixed offset (index 3, the " true" token). Its top logprobs
    # hold digits, which would otherwise be weighted into a score of about
    # 0.84 although the text path rejects the boolean.
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        _entry(
            " true",
            -0.1,
            top=[
                {"token": " true", "logprob": -0.1},
                {"token": " 8", "logprob": -2.0},
                {"token": " 9", "logprob": -2.3},
            ],
        ),
        _entry(", ", -0.01),
        _entry('"reason"', -0.01),
        _entry(': "', -0.01),
        _entry("ok", -0.01),
        _entry('"}', -0.01),
    ]
    content = '{"score": true, "reason": "ok"}'

    with pytest.raises(exceptions.MetricComputationError):
        parser.parse_litellm_model_output(
            _response(content, entries), name="g_eval", log_probs_supported=True
        )


def _score_reply(*score_tokens):
    """Content and token stream of a reply whose score spans the given tokens,
    each a list of (token, logprob) candidates, the written one first."""
    entries = [
        _entry('{"', -0.01),
        _entry("score", -0.01),
        _entry('":', -0.01),
        *(
            _entry(
                *candidates[0],
                top=[{"token": token, "logprob": lp} for token, lp in candidates],
            )
            for candidates in score_tokens
        ),
        _entry(", ", -0.01),
        _entry('"reason"', -0.01),
        _entry(": ", -0.01),
        _entry('"ok"', -0.01),
        _entry("}", -0.01),
    ]
    return "".join(entry["token"] for entry in entries), entries


def test_parser__split_ten_with_first_token_five_alternative__scores_zero_point_eight():
    # '10' split as '1'+'0' with P('1')=0.6, P('5')=0.4, P('0'|prefix)=1.
    # Pairing '5' with the '0' predicted after '1' invents 50 and discards
    # the alternative; the '5' is a complete score of 5, so the weighted
    # mean is 0.8, the same as a single-token {'10': .6, '5': .4}.
    content, entries = _score_reply(
        [("1", math.log(0.6)), ("5", math.log(0.4))],
        [("0", math.log(1.0))],
    )
    result = parser.parse_litellm_model_output(
        _response(content, entries), name="g_eval", log_probs_supported=True
    )
    assert result.value == pytest.approx(0.8, abs=1e-9)


def test_parser__split_ten_with_first_token_zero_alternative__does_not_borrow_continuation():
    # Second-token probabilities are P(digit | chosen prefix '1'). A
    # first-position '0' is a complete score of 0; combining it with '8'
    # predicted after '1' would invent 08.
    # P('1')=0.6, P('0')=0.4; P('0'|prefix)=0.75, P('8'|prefix)=0.25.
    # Mass: 10 at 0.6*0.75=0.45, 0 at 0.4; mean = 0.45/(0.45+0.4).
    content, entries = _score_reply(
        [("1", math.log(0.6)), ("0", math.log(0.4))],
        [("0", math.log(0.75)), ("8", math.log(0.25))],
    )
    result = parser.parse_litellm_model_output(
        _response(content, entries), name="g_eval", log_probs_supported=True
    )
    assert result.value == pytest.approx(0.45 / (0.45 + 0.4), abs=1e-9)


def test_parser__single_token_ten_with_five_alternative__scores_zero_point_eight():
    # Control: the same distribution in one token already returns 0.8, and
    # the split-token case above must match it.
    content, entries = _score_reply(
        [("10", math.log(0.6)), ("5", math.log(0.4))],
    )
    result = parser.parse_litellm_model_output(
        _response(content, entries), name="g_eval", log_probs_supported=True
    )
    assert result.value == pytest.approx(0.8, abs=1e-9)


# The weighting drops candidates above 10, so without the check on the text
# score each reply gets the score in its comment, from the candidates left over.
_OFF_SCALE_REPLIES = [
    pytest.param(*_score_reply([("11", -0.1), ("1", -2.3)]), id="11"),  # 0.1
    pytest.param(
        *_score_reply([("85", -0.1), ("8", -2.8), ("9", -3.2)]), id="85"
    ),  # 0.84
    pytest.param(
        *_score_reply([("8", -0.1), ("1", -2.3)], [("5", -0.1), ("0", -2.3)]),
        id="85-in-two-tokens",
    ),  # 1.0, from "1" + "0"
    pytest.param(*_score_reply([("100", -0.1), ("10", -2.2)]), id="100"),  # 1.0
    pytest.param(
        *_score_reply([("1", -0.01)], [("0", -0.01)], [("0", -0.01)]),
        id="100-in-three-tokens",
    ),  # 0.1, from the first digit alone
]

# With logprobs the reply is parsed inside get_provider_response, which raises
# the parser's error as BaseLLMError with the same message.
_SCORING_ERROR_PER_PATH = [
    pytest.param(True, exceptions.BaseLLMError, id="logprobs"),
    pytest.param(False, exceptions.MetricComputationError, id="no-logprobs"),
]


@pytest.mark.parametrize("logprobs, expected_error", _SCORING_ERROR_PER_PATH)
@pytest.mark.parametrize("content, entries", _OFF_SCALE_REPLIES)
def test_geval__score_off_the_scale__raises(
    monkeypatch, content, entries, logprobs, expected_error
):
    metric, _ = _geval_on_stubbed_provider(monkeypatch, content, entries, logprobs)

    with pytest.raises(expected_error, match=logging_messages.GEVAL_SCORE_CALC_FAILED):
        metric.score("any input")


@pytest.mark.asyncio
@pytest.mark.parametrize("logprobs, expected_error", _SCORING_ERROR_PER_PATH)
@pytest.mark.parametrize("content, entries", _OFF_SCALE_REPLIES)
async def test_geval__score_off_the_scale__raises_async(
    monkeypatch, content, entries, logprobs, expected_error
):
    metric, _ = _geval_on_stubbed_provider(monkeypatch, content, entries, logprobs)

    with pytest.raises(expected_error, match=logging_messages.GEVAL_SCORE_CALC_FAILED):
        await metric.ascore("any input")


# Every candidate below is 10, so the weighted mean is 10 and the score 1.0.
# Dividing the weighted sum by the probability mass rounds either way: a hair
# below 1.0 is harmless, but a hair above (about 1 logprob in 100 in these
# sweeps) failed the [0, 1] check and the whole metric with it.
_LOGPROB_SWEEP = [-index / 1000 for index in range(1, 501)]

_ALL_MASS_ON_TEN = [
    pytest.param(lambda lp: _score_reply([("10", lp)]), id="10"),
    pytest.param(
        lambda lp: _score_reply([("1", lp)], [("0", lp)]),
        id="10-in-two-tokens",
    ),
    pytest.param(
        lambda lp: _score_reply([("10", lp), (" 10", lp - 1.0)]),
        id="10-twice-in-the-candidates",
    ),
]


def _is_rounded_perfect_score(value):
    return value <= 1.0 and value == pytest.approx(1.0, abs=1e-15)


def _bad_scores(score_for, logprobs):
    """Run every logprob and return each one that fails, with the error or value."""
    bad = {}
    for lp in logprobs:
        try:
            value = score_for(lp)
        except Exception as error:  # noqa: BLE001 - reported per logprob below
            bad[lp] = repr(error)
            continue
        if not _is_rounded_perfect_score(value):
            bad[lp] = value
    return bad


@pytest.mark.parametrize("reply_for", _ALL_MASS_ON_TEN)
def test_parser__all_logprob_mass_on_ten__scores_one(reply_for):
    def score_for(lp):
        return parser.parse_litellm_model_output(
            _response(*reply_for(lp)), name="g_eval", log_probs_supported=True
        ).value

    assert _bad_scores(score_for, _LOGPROB_SWEEP) == {}


def test_geval__all_logprob_mass_on_ten__scores_one(monkeypatch):
    def score_for(lp):
        content, entries = _score_reply([("10", lp)])
        metric, _ = _geval_on_stubbed_provider(monkeypatch, content, entries)
        return metric.score("any input").value

    assert _bad_scores(score_for, _LOGPROB_SWEEP[:100]) == {}


@pytest.mark.asyncio
async def test_geval__all_logprob_mass_on_ten__scores_one_async(monkeypatch):
    bad = {}
    for lp in _LOGPROB_SWEEP[:100]:
        content, entries = _score_reply([("10", lp)])
        metric, _ = _geval_on_stubbed_provider(monkeypatch, content, entries)
        try:
            value = (await metric.ascore("any input")).value
        except Exception as error:  # noqa: BLE001 - reported per logprob below
            bad[lp] = repr(error)
            continue
        if not _is_rounded_perfect_score(value):
            bad[lp] = value

    assert bad == {}


def test_parser__weighted_score_above_ten__raises(monkeypatch):
    # Only rounding is let through: a weighted mean that is really above 10 is
    # still rejected. No reply can produce one, since off-scale tokens are
    # rejected before weighting, so the weighted sums are stubbed to reach
    # this branch.
    monkeypatch.setattr(
        parser, "_weighted_score_sums", lambda entries, indices: (1.0, 10.5, "10")
    )
    content, entries = _score_reply([("10", -0.01)])

    with pytest.raises(exceptions.MetricComputationError):
        parser.parse_litellm_model_output(
            _response(content, entries), name="g_eval", log_probs_supported=True
        )


def test_parser__nan_logprob__raises():
    content, entries = _score_reply([("10", float("nan"))])

    with pytest.raises(exceptions.MetricComputationError):
        parser.parse_litellm_model_output(
            _response(content, entries), name="g_eval", log_probs_supported=True
        )
