"""Character n-gram F-score (chrF/chrF++) metric wrapper."""

from __future__ import annotations

import collections
import math
import numbers
import string
from typing import Any, Callable, Optional, Sequence, Union

from opik.evaluation.metrics.base_metric import BaseMetric
from opik.evaluation.metrics.score_result import ScoreResult
from opik.exceptions import MetricComputationError

try:  # pragma: no cover - optional dependency
    from nltk.translate import chrf_score as nltk_chrf_score
except ImportError:  # pragma: no cover - optional dependency
    nltk_chrf_score = None

ChrFFn = Callable[[Sequence[str], Sequence[str]], float]


def _text_length(text: Sequence[str], ignore_whitespace: bool) -> int:
    # Counted the way NLTK counts: without whitespace when it is ignored.
    if ignore_whitespace:
        return sum(1 for char in text if not char.isspace())
    return len(text)


def _effective_char_order(
    candidate: Sequence[str],
    reference: Sequence[str],
    char_order: int,
    ignore_whitespace: bool,
) -> int:
    # NLTK averages the f-score over every order up to ``max_len``, and an order
    # longer than the text has no n-grams and scores 0, which drags even identical
    # short strings below 1.0. Like sacrebleu's effective order, only average over
    # orders both sides can produce.
    shortest = min(
        _text_length(candidate, ignore_whitespace),
        _text_length(reference, ignore_whitespace),
    )
    return max(1, min(char_order, shortest))


def _ngram_counts(
    sequence: Sequence[str], order: int
) -> collections.Counter[tuple[str, ...]]:
    return collections.Counter(
        tuple(sequence[index : index + order])
        for index in range(len(sequence) - order + 1)
    )


def _word_tokens(text: str) -> list[str]:
    # sacrebleu's chrF++ tokenisation: split on whitespace, then split one
    # punctuation character off the end of a word, or else off its start.
    # "France." is the two tokens "France" and ".", while "don't" and
    # "state-of-the-art" stay single tokens.
    tokens: list[str] = []
    for word in text.split():
        if len(word) > 1 and word[-1] in string.punctuation:
            tokens += [word[:-1], word[-1]]
        elif len(word) > 1 and word[0] in string.punctuation:
            tokens += [word[0], word[1:]]
        else:
            tokens.append(word)
    return tokens


def _chrf_plus_plus(
    candidate: str,
    reference: str,
    beta: float,
    char_order: int,
    word_order: int,
    ignore_whitespace: bool,
) -> float:
    # chrF++ averages precision and recall over the character n-gram orders
    # and the word n-gram orders together, then combines the averages with
    # the F-beta formula. Only orders both sides can produce are averaged,
    # for the same reason _effective_char_order clamps the character orders:
    # otherwise identical short strings would score below 1.0.
    if ignore_whitespace:
        candidate_chars = [char for char in candidate if not char.isspace()]
        reference_chars = [char for char in reference if not char.isspace()]
    else:
        candidate_chars = list(candidate)
        reference_chars = list(reference)
    candidate_words = _word_tokens(candidate)
    reference_words = _word_tokens(reference)

    precisions = []
    recalls = []

    def add_order(
        candidate_sequence: Sequence[str],
        reference_sequence: Sequence[str],
        order: int,
    ) -> None:
        candidate_counts = _ngram_counts(candidate_sequence, order)
        reference_counts = _ngram_counts(reference_sequence, order)
        matches = sum((candidate_counts & reference_counts).values())
        precisions.append(matches / sum(candidate_counts.values()))
        recalls.append(matches / sum(reference_counts.values()))

    effective_char_order = _effective_char_order(
        candidate,
        reference,
        char_order=char_order,
        ignore_whitespace=ignore_whitespace,
    )
    for order in range(1, effective_char_order + 1):
        add_order(candidate_chars, reference_chars, order)

    effective_word_order = min(word_order, len(candidate_words), len(reference_words))
    for order in range(1, effective_word_order + 1):
        add_order(candidate_words, reference_words, order)

    precision = sum(precisions) / len(precisions)
    recall = sum(recalls) / len(recalls)
    if precision == 0.0 or recall == 0.0:
        return 0.0
    beta_squared = beta**2
    return float(
        (1 + beta_squared) * precision * recall / (beta_squared * precision + recall)
    )


class ChrF(BaseMetric):
    """
    Compute chrF / chrF++ scores between a candidate string and references.

    With ``word_order=0`` (the default) the implementation delegates to
    ``nltk.translate.chrf_score``, which computes chrF (character n-gram
    overlap). With ``word_order > 0`` it computes chrF++ itself, averaging
    precision and recall over the character and word n-gram orders together,
    because the NLTK backend has no word n-grams. A custom ``chrf_fn``
    replaces both backends and is responsible for honouring ``word_order``
    itself, as it is not passed to the callable.
    Scores range from `0.0` (no overlap) to `1.0` (perfect match).

    References:
      - Popović, "chrF: character n-gram F-score for automatic MT evaluation" (WMT 2015)
        https://aclanthology.org/W15-3049/
      - Popović, "chrF++: words helping character n-grams" (WMT 2017)
        https://aclanthology.org/W17-4770/
      - NLTK chrf_score module documentation
        https://www.nltk.org/api/nltk.translate.chrf_score.html
      - Hugging Face Evaluate: chrF metric overview
        https://huggingface.co/spaces/evaluate-metric/chrf

    Args:
        name: Display name for the metric result. Defaults to ``"chrf_metric"``.
        track: Whether to automatically track metric results. Defaults to ``True``.
        project_name: Optional tracking project name. Defaults to ``None``.
        beta: Weighting between precision and recall (``beta = 2`` is standard).
        ignore_whitespace: Whether whitespace is ignored before scoring. Defaults
            to ``True`` to match chrF's historical (implicit) behaviour.
        char_order: Maximum character n-gram order.
        word_order: Maximum word n-gram order for chrF++. ``0`` (the default)
            computes plain chrF; ``2`` is the usual chrF++ setting.
        lowercase: Whether to lowercase candidate and references prior to scoring.
        chrf_fn: Optional custom scoring callable for testing or offline usage.

    Raises:
        ValueError: If ``beta`` is not a finite number, if ``char_order`` is not an
            integer of at least 1, or if ``word_order`` is not an integer of at
            least 0. Two caller-visible details:

            - ``bool`` is rejected for all three, even though Python treats it
              as an integer -- ``beta=True`` would otherwise score as ``beta=1``
              and ``word_order=True`` as ``word_order=1``.
            - a finite ``beta`` is accepted whatever its sign, and the sign is
              ignored: chrF combines precision and recall through ``beta ** 2``,
              so ``beta=-2`` scores identically to ``beta=2`` and ``beta=0``
              scores on precision alone.

    Example:
        >>> from opik.evaluation.metrics import ChrF
        >>> metric = ChrF(beta=2.0, char_order=6, lowercase=True)
        >>> result = metric.score(
        ...     output="The quick brown fox",
        ...     reference="The quick brown fox jumps",
        ... )
        >>> round(result.value, 4)  # doctest: +SKIP
        0.7692
    """

    def __init__(
        self,
        name: str = "chrf_metric",
        track: bool = True,
        project_name: Optional[str] = None,
        beta: float = 2.0,
        ignore_whitespace: bool = True,
        char_order: int = 6,
        word_order: int = 0,
        lowercase: bool = False,
        chrf_fn: Optional[ChrFFn] = None,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)

        # Validate the numeric arguments before the environment, for the same
        # reason BaseBLEU validates n_grams and weights: a bad beta is a bad beta
        # whether or not NLTK happens to be installed. Without this, a non-numeric
        # beta (a string from a config file, say) raises TypeError inside NLTK and
        # the fallback below silently scores it with NLTK's own beta=3.0 instead of
        # the beta=2.0 the caller asked for. `bool` is a subclass of `int`, and
        # True would otherwise quietly mean 1.
        # `numbers.Real` / `numbers.Integral` rather than `float` / `int`, so
        # numpy scalars from a DataFrame or a config file are accepted. `bool` is
        # registered as `numbers.Integral`, so the guard has to stay explicit.
        if not isinstance(beta, (int, float, numbers.Real)) or isinstance(beta, bool):
            raise ValueError(f"beta must be a number, got {type(beta).__name__}.")

        if not math.isfinite(beta):
            raise ValueError(f"beta must be finite, got {beta}.")

        if not isinstance(char_order, (int, numbers.Integral)) or isinstance(
            char_order, bool
        ):
            raise ValueError(
                f"char_order must be an integer, got {type(char_order).__name__}."
            )

        if char_order < 1:
            raise ValueError(f"char_order must be at least 1, got {char_order}.")

        if not isinstance(word_order, (int, numbers.Integral)) or isinstance(
            word_order, bool
        ):
            raise ValueError(
                f"word_order must be an integer, got {type(word_order).__name__}."
            )

        if word_order < 0:
            raise ValueError(f"word_order must be at least 0, got {word_order}.")

        # Numpy scalars are `numbers.Real`, but NLTK's chrF divides by
        # `beta ** 2 * precision + recall` with numpy semantics, so a numpy beta
        # turns a legitimately zero denominator into NaN instead of raising. Pass
        # NLTK a plain float. `char_order` needs no such conversion: it reaches
        # NLTK as `max_len`, where numpy integers already behave.
        self._beta = float(beta)
        self._ignore_whitespace = ignore_whitespace
        self._char_order = char_order
        self._word_order = int(word_order)
        self._lowercase = lowercase

        if chrf_fn is not None:
            self._chrf_fn = chrf_fn
        elif self._word_order > 0:
            # NLTK only counts character n-grams, so chrF++ is computed here.
            def _compute_chrf_plus_plus(
                candidate: Sequence[str], references: Sequence[str]
            ) -> float:
                return max(
                    _chrf_plus_plus(
                        str(candidate),
                        reference,
                        beta=self._beta,
                        char_order=self._char_order,
                        word_order=self._word_order,
                        ignore_whitespace=self._ignore_whitespace,
                    )
                    for reference in references
                )

            self._chrf_fn = _compute_chrf_plus_plus
        else:
            if nltk_chrf_score is None:  # pragma: no cover - optional dependency
                raise ImportError(
                    "chrF metric requires the optional 'nltk' package. Install via"
                    " `pip install nltk` or provide `chrf_fn`."
                )

            def _score_single(candidate: Sequence[str], reference: str) -> float:
                try:
                    return float(
                        nltk_chrf_score.sentence_chrf(
                            reference,
                            candidate,
                            max_len=_effective_char_order(
                                candidate,
                                reference,
                                char_order=self._char_order,
                                ignore_whitespace=self._ignore_whitespace,
                            ),
                            beta=self._beta,
                            ignore_whitespace=self._ignore_whitespace,
                        )
                    )
                except TypeError:
                    # Older NLTK versions expose the helper with fewer keyword
                    # arguments. The constructor rejects a non-numeric beta and a
                    # non-positive char_order, so the only TypeError left to reach
                    # here is the call signature itself.
                    return float(nltk_chrf_score.sentence_chrf(reference, candidate))

            def _compute(candidate: Sequence[str], references: Sequence[str]) -> float:
                # NLTK's ``sentence_chrf`` supports only a single reference; passing
                # a list of references makes it misinterpret the input and return a
                # wrong score. For multiple references, score against each one and
                # take the best match (standard multi-reference chrF semantics).
                return max(_score_single(candidate, ref) for ref in references)

            self._chrf_fn = _compute

    def score(
        self,
        output: str,
        reference: Union[str, Sequence[str]],
        **ignored_kwargs: Any,
    ) -> ScoreResult:
        if not output.strip():
            raise MetricComputationError("Candidate is empty (chrF metric).")
        if isinstance(reference, str):
            references = [reference]
        else:
            references = list(reference)
        if not references or any(not ref.strip() for ref in references):
            raise MetricComputationError("Reference is empty (chrF metric).")

        if self._lowercase:
            output_text = output.lower()
            references = [ref.lower() for ref in references]
        else:
            output_text = output

        value = self._chrf_fn(output_text, references)

        return ScoreResult(
            value=float(value),
            name=self.name,
            reason=f"chrF score: {float(value):.4f}",
        )
