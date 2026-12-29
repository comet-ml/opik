from typing import List

from google.genai import types as genai_types


# Only text parts (optionally flagged as thought) are merged, so that no
# other payload carried by a part gets dropped.
def _is_mergeable_text_part(part: genai_types.Part) -> bool:
    set_fields = set(part.model_dump(exclude_none=True).keys())
    return "text" in set_fields and set_fields <= {"text", "thought"}


def _parts_of(
    response: genai_types.GenerateContentResponse,
) -> List[genai_types.Part]:
    if not response.candidates:
        return []
    content = response.candidates[0].content
    if content is None:
        return []
    return content.parts or []


def aggregate_response_content_items(
    items: List[genai_types.GenerateContentResponse],
) -> genai_types.GenerateContentResponse:
    """Fold streamed ``GenerateContentResponse`` chunks into one response.

    Every chunk's first candidate is walked in arrival order: consecutive
    text parts with the same ``thought`` value are concatenated into a
    single part, while every other part (function calls, inline data, ...)
    is kept as its own part, in order. Metadata (model version, usage,
    ...) comes from the last chunk, with the candidate taken from the last
    chunk that has one.
    """
    if not items:
        return genai_types.GenerateContentResponse()

    merged_parts: List[genai_types.Part] = []
    for item in items:
        for part in _parts_of(item):
            part_copy = part.model_copy(deep=True)
            if (
                _is_mergeable_text_part(part_copy)
                and merged_parts
                and _is_mergeable_text_part(merged_parts[-1])
                and merged_parts[-1].thought == part_copy.thought
            ):
                merged_parts[-1].text = (merged_parts[-1].text or "") + (
                    part_copy.text or ""
                )
            else:
                merged_parts.append(part_copy)

    aggregated = items[-1].model_copy(deep=True)
    if not aggregated.candidates:
        # A usage-only trailing chunk carries no candidate to hold the
        # parts; borrow the candidate shape from the last chunk that has
        # one, keeping the trailing chunk's response-level metadata.
        for item in reversed(items):
            if item.candidates:
                aggregated.candidates = [item.candidates[0].model_copy(deep=True)]
                break
    if aggregated.candidates:
        first_candidate = aggregated.candidates[0]
        if first_candidate.content is None:
            first_candidate.content = genai_types.Content(
                role="model", parts=merged_parts
            )
        else:
            first_candidate.content.parts = merged_parts
        aggregated.candidates = [first_candidate]

    return aggregated
