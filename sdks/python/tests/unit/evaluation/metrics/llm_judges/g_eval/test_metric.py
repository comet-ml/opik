import json

from opik.evaluation import metrics
from opik.evaluation.models import base_model


class _RecordingJudge(base_model.OpikBaseModel):
    """Answers the chain-of-thought call, then the scoring call, and keeps both."""

    def __init__(self, chain_of_thought):
        super().__init__(model_name="recording-judge")
        self._chain_of_thought = chain_of_thought
        self.calls = []

    def generate_string(self, input, response_format=None, **kwargs):
        raise NotImplementedError

    def generate_provider_response(self, messages, **kwargs):
        raise NotImplementedError

    def generate_chat_completion(self, messages, response_format=None, **kwargs):
        self.calls.append(messages)
        if response_format is None:
            return {"role": "assistant", "content": self._chain_of_thought}
        return {
            "role": "assistant",
            "content": json.dumps({"score": 10, "reason": "faithful"}),
        }


def test_g_eval__evaluation_steps_name_no_scale__scoring_call_states_the_0_to_10_range():
    # The generated steps do not always repeat the scale; when they don't, the
    # scoring call is the only place left that can tell the judge the range.
    judge = _RecordingJudge(chain_of_thought="1. Compare each claim with the context.")
    metric = metrics.GEval(
        task_introduction="Judge the faithfulness of the answer to the context.",
        evaluation_criteria="The answer must not add facts the context lacks.",
        model=judge,
        track=False,
    )

    result = metric.score(output="Paris is the capital of France.")

    assert result.value == 1.0
    _, scoring_messages = judge.calls
    system_message = next(m for m in scoring_messages if m["role"] == "system")
    assert "an integer from 0 to 10" in system_message["content"]
