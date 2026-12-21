from litellm.types.utils import Delta, ModelResponseStream, StreamingChoices, Usage

from opik.integrations.litellm import completion_chunks_aggregator


PROVIDER = {"custom_llm_provider": "deepseek"}


def _chunk(hidden_params, **kwargs) -> ModelResponseStream:
    chunk = ModelResponseStream(id="chatcmpl-1", model="deepseek-chat", **kwargs)
    chunk._hidden_params = hidden_params
    return chunk


def _stream(first_hidden_params=PROVIDER, last_hidden_params=PROVIDER):
    return [
        _chunk(
            first_hidden_params,
            choices=[StreamingChoices(index=0, delta=Delta(content="Hello"))],
        ),
        _chunk(
            last_hidden_params,
            choices=[
                StreamingChoices(index=0, delta=Delta(content=""), finish_reason="stop")
            ],
            usage=Usage(prompt_tokens=1000, completion_tokens=200, total_tokens=1200),
        ),
    ]


def test_aggregate__stream_from_litellm__keeps_the_provider():
    aggregated = completion_chunks_aggregator.aggregate(_stream())

    assert aggregated._hidden_params["custom_llm_provider"] == "deepseek"


def test_aggregate__provider_only_on_first_chunk__keeps_the_provider():
    aggregated = completion_chunks_aggregator.aggregate(_stream(last_hidden_params={}))

    assert aggregated._hidden_params["custom_llm_provider"] == "deepseek"


def test_aggregate__last_chunk_hidden_params_none__still_aggregates():
    aggregated = completion_chunks_aggregator.aggregate(
        _stream(last_hidden_params=None)
    )

    assert aggregated.choices[0].message.content == "Hello"
    assert aggregated._hidden_params["custom_llm_provider"] == "deepseek"


def test_aggregate__usage_on_final_chunk_without_choices__keeps_the_usage():
    stream = [
        _chunk(
            PROVIDER,
            choices=[StreamingChoices(index=0, delta=Delta(content="Hello"))],
        ),
        _chunk(
            PROVIDER,
            choices=[],
            usage=Usage(prompt_tokens=1000, completion_tokens=200, total_tokens=1200),
        ),
    ]

    aggregated = completion_chunks_aggregator.aggregate(stream)

    assert aggregated.choices[0].message.content == "Hello"
    assert aggregated.usage.prompt_tokens == 1000
    assert aggregated.usage.completion_tokens == 200
