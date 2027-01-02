"""Text normalization helpers for LLM outputs."""

from __future__ import annotations

import re

# Periods end a sentence only when whitespace or the end of the text follows them,
# so "2.5" and "example.com" stay whole. So do these abbreviations, unless they end
# the text. "etc." is left out because it often ends a sentence.
_NOT_ABBREVIATION = (
    r"(?<!\b[Ee]\.g)(?<!\b[Ii]\.e)(?<!\bMr)(?<!\bMrs)(?<!\bMs)(?<!\bDr)(?<!\bvs)"
)
_SENTENCE_END = re.compile(rf"(?<!\.)\.+(?=\s*$)|(?<!\.){_NOT_ABBREVIATION}\.+(?=\s)")


def split_sentences(text: str) -> list[str]:
    """Split text at sentence-ending periods, dropping the periods and blank parts."""
    return [part.strip() for part in _SENTENCE_END.split(text) if part.strip()]


def normalize_llm_text(text: str) -> str:
    """Normalize LLM responses for parsing and fingerprinting."""
    if not isinstance(text, str):
        return str(text)
    # Normalize newlines and whitespace.
    normalized = text.replace("\r\n", "\n").replace("\r", "\n").strip()
    # Collapse excessive blank lines and spaces.
    normalized = "\n".join(line.rstrip() for line in normalized.splitlines())
    # Remove fenced JSON blocks if present.
    if normalized.startswith("```"):
        normalized = normalized.strip("`")
        if normalized.lower().startswith("json"):
            normalized = normalized[4:]
    return normalized.strip()
