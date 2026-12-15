"""Reference scores for GEval with a scripted judge.

Each case scripts one judge reply: its text, and the probability of every candidate
at each score token. The expected score is worked out by hand from those
probabilities. The cases go through ``GEval.score`` and ``GEval.ascore``. Where the score
doesn't depend on the probabilities, they run with and without logprobs, so both paths
are held to the same answer.
"""

import math
from types import SimpleNamespace
from typing import Any, Dict, List

import pytest

from opik import exceptions, logging_messages
from opik.evaluation.metrics.llm_judges.g_eval import metric as g_eval_metric
from opik.evaluation.models import base_model

# One score token: its candidates and their probabilities. The first one is the
# token the judge wrote.
ScoreToken = Dict[str, float]

REASON = "scripted reason"


def _entry(candidates: ScoreToken) -> Dict[str, Any]:
    top_logprobs = [
        {"token": token, "logprob": math.log(probability)}
        for token, probability in candidates.items()
    ]
    return {**top_logprobs[0], "top_logprobs": top_logprobs}


def _scripted_reply(score_tokens: List[ScoreToken]) -> SimpleNamespace:
    entries = [
        _entry(candidates)
        for candidates in [
            {'{"': 1.0},
            {"score": 1.0},
            {'":': 1.0},
            *score_tokens,
            {', "': 1.0},
            {"reason": 1.0},
            {'": "': 1.0},
            {REASON: 1.0},
            {'"}': 1.0},
        ]
    ]
    content = "".join(entry["token"] for entry in entries)
    return SimpleNamespace(
        choices=[{"message": {"content": content}, "logprobs": {"content": entries}}]
    )


class ScriptedJudge(base_model.OpikBaseModel):
    """Gives the same reply to every call, whichever path asks for it."""

    def __init__(self, score_tokens: List[ScoreToken], logprobs: bool) -> None:
        super().__init__(model_name="scripted-judge")
        self._reply = _scripted_reply(score_tokens)
        self._logprobs = logprobs

    @property
    def supported_features(self) -> base_model.ModelFeatures:
        return base_model.ModelFeatures(logprobs=self._logprobs)

    def generate_string(self, input: str, *args: Any, **kwargs: Any) -> str:
        return self._reply.choices[0]["message"]["content"]

    def generate_provider_response(self, messages: Any, **kwargs: Any) -> Any:
        assert self._logprobs, "only the logprob path reads the provider response"
        return self._reply

    async def agenerate_provider_response(self, messages: Any, **kwargs: Any) -> Any:
        return self.generate_provider_response(messages)

    def generate_chat_completion(
        self, messages: Any, *args: Any, **kwargs: Any
    ) -> base_model.ConversationDict:
        return {"role": "assistant", "content": self.generate_string("")}

    async def agenerate_chat_completion(
        self, messages: Any, *args: Any, **kwargs: Any
    ) -> base_model.ConversationDict:
        return self.generate_chat_completion(messages)


def _g_eval(score_tokens: List[ScoreToken], logprobs: bool) -> g_eval_metric.GEval:
    return g_eval_metric.GEval(
        task_introduction="You grade the answer.",
        evaluation_criteria="Return an integer score from 0 to 10.",
        model=ScriptedJudge(score_tokens, logprobs=logprobs),
        track=False,
    )


CERTAIN_REPLIES = [
    *[
        pytest.param([{str(score): 1.0}], score / 10, id=f"{score}")
        for score in range(11)
    ],
    pytest.param([{"1": 1.0}, {"0": 1.0}], 1.0, id="10-in-two-tokens"),
]


@pytest.mark.parametrize("logprobs", [True, False])
@pytest.mark.parametrize("score_tokens,expected", CERTAIN_REPLIES)
def test_score__judge_is_certain__same_value_with_and_without_logprobs(
    score_tokens, expected, logprobs
):
    result = _g_eval(score_tokens, logprobs).score(output="answer")

    assert result.value == pytest.approx(expected)
    assert result.reason == REASON


@pytest.mark.parametrize(
    "score_tokens,expected",
    [
        # (8 * 0.5 + 7 * 0.25 + 9 * 0.25) / 1.0 = 8.0
        pytest.param([{"8": 0.5, "7": 0.25, "9": 0.25}], 0.80, id="symmetric"),
        # (9 * 0.6 + 4 * 0.4) / 1.0 = 7.0
        pytest.param([{"9": 0.6, "4": 0.4}], 0.70, id="pulled-down"),
        # 11 is off the scale, so its 0.2 is left out: (10 * 0.6 + 5 * 0.2) / 0.8 = 8.75
        pytest.param(
            [{"10": 0.6, "5": 0.2, "11": 0.2}], 0.875, id="off-scale-alternative"
        ),
        # "10" = 1.0 * 0.75, "11" is off the scale: 7.5 / 0.75 = 10.0
        pytest.param(
            [{"1": 1.0}, {"0": 0.75, "1": 0.25}], 1.0, id="off-scale-second-digit"
        ),
    ],
)
def test_score__judge_is_unsure__weights_candidates_by_probability(
    score_tokens, expected
):
    result = _g_eval(score_tokens, logprobs=True).score(output="answer")

    assert result.value == pytest.approx(expected)


# `get_provider_response` re-raises whatever happens inside it as `BaseLLMError`, so the
# logprob path reports the parser's error under that type, with the same message.
SCORING_ERRORS = (exceptions.MetricComputationError, exceptions.BaseLLMError)

OFF_SCALE_REPLIES = [
    # Each comment gives the score the remaining candidates would add up to.
    pytest.param([{"11": 0.9, "1": 0.1}], id="11"),  # 0.1
    pytest.param([{"85": 0.9, "8": 0.06, "9": 0.04}], id="85"),  # 0.84
    pytest.param(
        [{"8": 0.9, "1": 0.1}, {"5": 0.9, "0": 0.1}], id="85-in-two-tokens"
    ),  # 1.0, from "1" + "0"
    pytest.param([{"100": 0.9, "10": 0.1}], id="100"),  # 1.0
    pytest.param(
        [{"1": 1.0}, {"0": 1.0}, {"0": 1.0}], id="100-in-three-tokens"
    ),  # 0.1, from the first digit alone
]


@pytest.mark.parametrize("logprobs", [True, False])
@pytest.mark.parametrize("score_tokens", OFF_SCALE_REPLIES)
def test_score__judge_replies_off_the_scale__raises_instead_of_scoring(
    score_tokens, logprobs
):
    with pytest.raises(SCORING_ERRORS, match=logging_messages.GEVAL_SCORE_CALC_FAILED):
        _g_eval(score_tokens, logprobs).score(output="answer")


@pytest.mark.asyncio
@pytest.mark.parametrize("logprobs", [True, False])
@pytest.mark.parametrize("score_tokens", OFF_SCALE_REPLIES)
async def test_ascore__judge_replies_off_the_scale__raises_instead_of_scoring(
    score_tokens, logprobs
):
    with pytest.raises(SCORING_ERRORS, match=logging_messages.GEVAL_SCORE_CALC_FAILED):
        await _g_eval(score_tokens, logprobs).ascore(output="answer")


@pytest.mark.asyncio
@pytest.mark.parametrize("logprobs", [True, False])
async def test_ascore__score_on_the_scale__happyflow(logprobs):
    result = await _g_eval([{"7": 1.0}], logprobs).ascore(output="answer")

    assert result.value == pytest.approx(0.7)
    assert result.reason == REASON
