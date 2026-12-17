from litellm.types.utils import Delta, ModelResponseStream, StreamingChoices, Usage

from opik.integrations.litellm import completion_chunks_aggregator


def _chunk(**kwargs) -> ModelResponseStream:
    chunk = ModelResponseStream(id="chatcmpl-1", model="deepseek-chat", **kwargs)
    chunk._hidden_params = {"custom_llm_provider": "deepseek"}
    return chunk


def _stream():
    return [
        _chunk(choices=[StreamingChoices(index=0, delta=Delta(content="Hello"))]),
        _chunk(
            choices=[
                StreamingChoices(index=0, delta=Delta(content=""), finish_reason="stop")
            ],
            usage=Usage(prompt_tokens=1000, completion_tokens=200, total_tokens=1200),
        ),
    ]


def test_aggregate__stream_from_litellm__keeps_the_provider():
    aggregated = completion_chunks_aggregator.aggregate(_stream())

    assert aggregated._hidden_params["custom_llm_provider"] == "deepseek"
