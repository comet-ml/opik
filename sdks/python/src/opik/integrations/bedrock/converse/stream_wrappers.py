from typing import Any, Callable, Dict, Iterator, List, Optional

from botocore import eventstream

from opik.api_objects import span, trace
from opik.decorator import generator_wrappers
from opik.integrations import _stream_wrappers


def wrap_stream(
    stream: eventstream.EventStream,
    capture_output: bool,
    span_to_end: span.SpanData,
    trace_to_end: Optional[trace.TraceData],
    generations_aggregator: Callable[[List[Any]], Any],
    response_metadata: Dict[str, Any],
    finally_callback: generator_wrappers.FinishGeneratorCallback,
) -> Iterator[Any]:
    def _aggregate_with_metadata(items: List[Any]) -> Any:
        output = generations_aggregator(items)
        output["ResponseMetadata"] = response_metadata
        return output

    return _stream_wrappers.wrap_sync_stream(
        stream=stream,
        span_to_end=span_to_end,
        trace_to_end=trace_to_end,
        generations_aggregator=_aggregate_with_metadata,
        finally_callback=finally_callback,
        capture_output=capture_output,
    )
