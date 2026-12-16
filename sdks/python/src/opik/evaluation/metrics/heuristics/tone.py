"""Rule-based tone metric for assistant responses."""

from __future__ import annotations

import re
from typing import Any, Iterable, Optional, Sequence

from opik.exceptions import MetricComputationError
from opik.evaluation.metrics.base_metric import BaseMetric
from opik.evaluation.metrics.heuristics import _text_normalization
from opik.evaluation.metrics.score_result import ScoreResult

# Default tone lexicons/phrases kept inline for easier discoverability.
_POSITIVE_LEXICON = {
    "appreciate",
    "assist",
    "glad",
    "helpful",
    "please",
    "thank",
    "welcome",
    "happy",
    "support",
    "great",
    "excellent",
    "wonderful",
}

_NEGATIVE_LEXICON = {
    "angry",
    "awful",
    "bad",
    "complain",
    "frustrated",
    "hate",
    "incompetent",
    "terrible",
    "useless",
    "stupid",
    "idiot",
}

_FORBIDDEN_PHRASES = {
    "shut up",
    "this is pointless",
    "not my problem",
    "i refuse to assist",
}


class Tone(BaseMetric):
    """
    Flag tone issues like excessive negativity, shouting, or forbidden phrases.

    Args:
        name: Display name for the metric result. Defaults to ``"tone_metric"``.
        track: Whether to automatically track results. Defaults to ``True``.
        project_name: Optional tracking project name. Defaults to ``None``.
        min_sentiment: Minimum sentiment score required (``-1.0`` to ``1.0`` scale).
        max_upper_ratio: Maximum allowed ratio of uppercase characters.
        max_exclamations: Cap on the number of exclamation marks.
        positive_lexicon: Optional iterable of positive tokens counted for sentiment.
        negative_lexicon: Optional iterable of negative tokens counted for sentiment.
        forbidden_phrases: Optional sequence of phrases that immediately fail the
            check.

        For each of the three above, ``None`` uses the built-in list and an
        empty iterable disables it.

    Example:
        >>> from opik.evaluation.metrics import Tone
        >>> metric = Tone(max_exclamations=2)
        >>> result = metric.score("THANK YOU for your patience!!!")
        >>> result.value  # doctest: +SKIP
        0.0
    """

    def __init__(
        self,
        name: str = "tone_metric",
        track: bool = True,
        project_name: Optional[str] = None,
        min_sentiment: float = -0.2,
        max_upper_ratio: float = 0.3,
        max_exclamations: int = 3,
        positive_lexicon: Optional[Iterable[str]] = None,
        negative_lexicon: Optional[Iterable[str]] = None,
        forbidden_phrases: Optional[Sequence[str]] = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        self._min_sentiment = min_sentiment
        self._max_upper_ratio = max_upper_ratio
        self._max_exclamations = max_exclamations
        # Lexicon words are cleaned like the output in score(), so a word that
        # legitimately contains a format character can match a token.
        self._positive = set(
            _text_normalization.reveal_hidden_text(word).lower()
            for word in (
                _POSITIVE_LEXICON if positive_lexicon is None else positive_lexicon
            )
        )
        self._negative = set(
            _text_normalization.reveal_hidden_text(word).lower()
            for word in (
                _NEGATIVE_LEXICON if negative_lexicon is None else negative_lexicon
            )
        )
        phrases = _FORBIDDEN_PHRASES if forbidden_phrases is None else forbidden_phrases
        # Phrases go through the same cleanup as the output in score(), so a
        # phrase that legitimately contains a format character (e.g. a
        # zero-width non-joiner in Persian) still matches. A phrase made only of
        # such characters would become "" and match everything, so it is dropped.
        self._forbidden = [
            _text_normalization.reveal_hidden_text(phrase).lower()
            for phrase in phrases
            if _text_normalization.reveal_hidden_text(phrase) or not phrase
        ]

    def score(self, output: str, **ignored_kwargs: Any) -> ScoreResult:
        revealed = _text_normalization.reveal_hidden_text(output)
        if not revealed or not revealed.strip():
            raise MetricComputationError("Text is empty (Tone metric).")

        tokens = re.findall(r"\b\w+\b", revealed.lower())
        if not tokens:
            raise MetricComputationError("Unable to tokenize text for Tone metric.")

        sentiment_score = self._compute_sentiment(tokens)
        upper_ratio = _uppercase_ratio(output)
        exclamation_count = output.count("!")
        # The spaced text covers an invisible character used in place of a space.
        phrase_texts = [
            revealed.lower(),
            _text_normalization.reveal_hidden_text(output, separator=" ").lower(),
        ]
        forbidden_hit = any(
            phrase in text for phrase in self._forbidden for text in phrase_texts
        )

        passes = (
            sentiment_score >= self._min_sentiment
            and upper_ratio <= self._max_upper_ratio
            and exclamation_count <= self._max_exclamations
            and not forbidden_hit
        )

        metadata = {
            "sentiment_score": sentiment_score,
            "uppercase_ratio": upper_ratio,
            "exclamation_count": exclamation_count,
            "forbidden_hit": forbidden_hit,
            "thresholds": {
                "min_sentiment": self._min_sentiment,
                "max_upper_ratio": self._max_upper_ratio,
                "max_exclamations": self._max_exclamations,
            },
        }

        reason = (
            "Tone is within configured guardrails"
            if passes
            else "Tone violates guardrails"
        )
        value = 1.0 if passes else 0.0
        return ScoreResult(
            value=value, name=self.name, reason=reason, metadata=metadata
        )

    def _compute_sentiment(self, tokens: Sequence[str]) -> float:
        pos_hits = sum(token in self._positive for token in tokens)
        neg_hits = sum(token in self._negative for token in tokens)
        total = pos_hits + neg_hits
        if total == 0:
            return 0.0
        return (pos_hits - neg_hits) / total


def _uppercase_ratio(text: str) -> float:
    letters = [char for char in text if char.isalpha()]
    if not letters:
        return 0.0
    upper = sum(1 for char in letters if char.isupper())
    return upper / len(letters)
