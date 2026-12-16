import warnings
from contextlib import contextmanager
from typing import Any, Iterator, List, Optional, Sequence, Tuple, Union

from opik.exceptions import MetricComputationError
from opik.evaluation.metrics import base_metric, score_result

try:
    from nltk.translate import bleu_score as nltk_bleu_score
except ImportError:
    nltk_bleu_score = None


def _validate_smoothing_method(smoothing_method: str) -> None:
    """Validate an NLTK SmoothingFunction method name.

    Raises ValueError if `smoothing_method` is not one of NLTK's
    SmoothingFunction methods (e.g. "method1", "method2"). This matches the
    existing eager-validation convention used for `n_grams` / `weights`, and
    prevents an unknown name from silently falling back to `method0` and
    producing a plausible-looking but wrong BLEU score.

    Defined at module level because it carries no instance state. `nltk_bleu_score`
    is guaranteed non-None when called from `BaseBLEU.__init__` (the ImportError
    guard runs first); we still guard defensively.
    """
    if nltk_bleu_score is None:
        raise ImportError(
            "`nltk` library is required for BLEU score calculation. "
            "Install via `pip install nltk`."
        )
    smoother = nltk_bleu_score.SmoothingFunction()
    valid_methods = sorted(
        a for a in dir(smoother) if a.startswith("method") and a[6:].isdigit()
    )
    if smoothing_method not in valid_methods:
        raise ValueError(
            f"Invalid smoothing_method {smoothing_method!r}. "
            f"Must be one of NLTK's SmoothingFunction methods: "
            f"{', '.join(valid_methods)}."
        )


class BaseBLEU(base_metric.BaseMetric):
    """
    Base class containing shared BLEU logic, such as handling n-grams, smoothing,
    and weights initialization. This class is not intended to be used directly.

    References:
      - BLEU: Papineni et al., "BLEU: a Method for Automatic Evaluation of Machine Translation" (ACL 2002)
        https://aclanthology.org/P02-1040/
      - NLTK BLEU documentation
        https://www.nltk.org/api/nltk.translate.bleu_score.html
      - Hugging Face Evaluate: BLEU metric overview
        https://huggingface.co/spaces/evaluate-metric/bleu

    Args:
        name: The name of the metric (e.g. "sentence_bleu_metric" or "corpus_bleu_metric").
        track: Whether to track the metric (depends on your system).
        n_grams: Up to which n-gram order to use (1 through n_grams). Must be an integer >= 1.
        smoothing_method: One of NLTK's SmoothingFunction methods (e.g. "method0", "method1", etc.).
        weights: Optional custom weights for n-gram orders. Must sum to 1.0. If None,
                 defaults to uniform distribution across `n_grams`.
        project_name: Optional project name to track the metric in for the cases when
            there are no parent span/trace to inherit project name from.

    Raises:
        ValueError: If `n_grams` is not an integer or is less than 1, or if `weights`
            does not have `n_grams` entries summing to 1.0.
        ImportError: If NLTK is not installed.
    """

    def __init__(
        self,
        name: str,
        track: bool,
        n_grams: int,
        smoothing_method: str,
        weights: Optional[List[float]],
        project_name: Optional[str],
    ):
        super().__init__(name=name, track=track, project_name=project_name)

        # Validate the arguments before the environment: a bad n_grams is a bad
        # n_grams whether or not NLTK happens to be installed. `bool` is a
        # subclass of `int`, and `True` would otherwise quietly mean 1.
        if not isinstance(n_grams, int) or isinstance(n_grams, bool):
            raise ValueError(
                f"n_grams must be an integer, got {type(n_grams).__name__}."
            )

        if n_grams < 1:
            raise ValueError(f"n_grams must be at least 1, got {n_grams}.")

        if nltk_bleu_score is None:
            raise ImportError(
                "`nltk` library is required for BLEU score calculation. "
                "Install via `pip install nltk`."
            )

        self.n_grams = n_grams
        self.smoothing_method = smoothing_method

        # Validate the smoothing method eagerly: an unknown name used to fall
        # through to `method0` silently (see _get_smoothing_func), producing a
        # plausible-looking but wrong score. Raise instead, matching the
        # existing convention for `n_grams` / `weights`. `nltk_bleu_score` is
        # guaranteed non-None here: the ImportError guard above already raised
        # when NLTK is unavailable.
        _validate_smoothing_method(self.smoothing_method)

        self._smoother = nltk_bleu_score.SmoothingFunction()

        if weights is None:
            self.weights = [1.0 / n_grams] * n_grams
        else:
            if len(weights) != n_grams:
                raise ValueError(
                    f"Length of weights ({len(weights)}) != n_grams ({n_grams})."
                )
            if abs(sum(weights) - 1.0) > 1e-6:
                raise ValueError("Weights must sum to 1.0")
            self.weights = weights

    def _get_smoothing_func(self) -> "nltk_bleu_score.SmoothingFunction":
        # `smoothing_method` is validated in __init__, so it always resolves to a
        # real SmoothingFunction method — no silent fallback to `method0`.
        return getattr(self._smoother, self.smoothing_method)

    def _truncate_weights(self, max_len: int) -> Tuple[float, ...]:
        used_order = min(self.n_grams, max_len)
        used_weights = self.weights[:used_order]
        total = sum(used_weights) or 1.0
        normalized = [w / total for w in used_weights]
        return tuple(normalized)


@contextmanager
def _suppress_bleu_warnings() -> Iterator[None]:
    with warnings.catch_warnings():
        warnings.filterwarnings(
            "ignore",
            message=r"The hypothesis contains 0 counts of 2-gram overlaps\.",
            category=UserWarning,
            module="nltk\\.translate\\.bleu_score",
        )
        yield


class SentenceBLEU(BaseBLEU):
    """
    Computes sentence-level BLEU for a single candidate string vs. one or more references.

    Raises:
        ValueError: At construction, if `n_grams` is not an integer or is less than 1,
            or if `weights` is invalid. See `BaseBLEU`.

    Example:
        >>> from opik.evaluation.metrics.heuristics.bleu import SentenceBLEU
        >>> metric = SentenceBLEU(n_grams=4, smoothing_method="method1")
        >>> result = metric.score("the cat is on the mat", "the cat is on the mat")
        >>> print(result.value)
        1.0
    """

    def __init__(
        self,
        name: str = "sentence_bleu_metric",
        track: bool = True,
        n_grams: int = 4,
        smoothing_method: str = "method1",
        weights: Optional[List[float]] = None,
        project_name: Optional[str] = None,
    ):
        super().__init__(
            name=name,
            track=track,
            n_grams=n_grams,
            smoothing_method=smoothing_method,
            weights=weights,
            project_name=project_name,
        )

    def score(
        self,
        output: str,
        reference: Union[str, List[str]],
        **ignored_kwargs: Any,
    ) -> score_result.ScoreResult:
        """
        Calculate sentence-level BLEU for one candidate vs. one or more references.

        Args:
            output: A single candidate string.
            reference: Either a single reference string or a list of reference strings.

        Returns:
            A `ScoreResult` with:
              - `value`: The sentence-level BLEU score (float).
              - `name`: The metric name.
              - `reason`: A short explanation (e.g. "Sentence-level BLEU...").

        Raises:
            MetricComputationError:
                - If the candidate or any reference is empty.
        """
        if not isinstance(output, str):
            raise MetricComputationError(
                f"SentenceBLEU metric requires a string 'output' argument, "
                f"got {type(output).__name__}"
            )
        if not output.strip():
            raise MetricComputationError("Candidate is empty (single-sentence BLEU).")

        # Convert references to tokenized lists
        if isinstance(reference, str):
            if not reference.strip():
                raise MetricComputationError(
                    "Reference is empty (single-sentence BLEU)."
                )
            ref_lists = [reference.lower().split()]
        else:
            # List of reference strings
            if not reference:
                raise MetricComputationError(
                    "Reference is empty (single-sentence BLEU)."
                )
            ref_lists = []
            for ref_str in reference:
                if not isinstance(ref_str, str):
                    raise MetricComputationError(
                        "SentenceBLEU metric requires string 'reference' items, "
                        f"got {type(ref_str).__name__}"
                    )
                if not ref_str.strip():
                    raise MetricComputationError(
                        "Encountered empty reference (single-sentence BLEU)."
                    )
                ref_lists.append(ref_str.lower().split())

        candidate_tokens = output.lower().split()
        used_weights = self._truncate_weights(len(candidate_tokens))
        smoothing_func = self._get_smoothing_func()

        try:
            with _suppress_bleu_warnings():
                bleu_val = nltk_bleu_score.sentence_bleu(
                    ref_lists,
                    candidate_tokens,
                    weights=used_weights,
                    smoothing_function=smoothing_func,
                )
        except ZeroDivisionError:
            bleu_val = 0.0

        return score_result.ScoreResult(
            value=bleu_val,
            name=self.name,
            reason=(
                f"Sentence-level BLEU (nltk, method={self.smoothing_method}): {bleu_val:.4f}"
            ),
        )


class CorpusBLEU(BaseBLEU):
    """
    Computes corpus-level BLEU for multiple candidate strings vs. matching references.

    Each element in `output` corresponds to one candidate. The parallel `reference`
    element can be either a single string or a list of reference strings for that candidate.

    Raises:
        ValueError: At construction, if `n_grams` is not an integer or is less than 1,
            or if `weights` is invalid. See `BaseBLEU`.

    Example:
        >>> from opik.evaluation.metrics.heuristics.bleu import CorpusBLEU
        >>> metric = CorpusBLEU(n_grams=4, smoothing_method="method1")
        >>> outputs = ["the cat is on the mat", "there is a cat here"]
        >>> references = [
        ...     "the cat is on the mat",
        ...     ["there is a cat here", "there is cat here"]
        ... ]
        >>> result = metric.score(outputs, references)
        >>> print(result.value)
    """

    def __init__(
        self,
        name: str = "corpus_bleu_metric",
        track: bool = True,
        n_grams: int = 4,
        smoothing_method: str = "method1",
        weights: Optional[List[float]] = None,
        project_name: Optional[str] = None,
    ):
        super().__init__(
            name=name,
            track=track,
            n_grams=n_grams,
            smoothing_method=smoothing_method,
            weights=weights,
            project_name=project_name,
        )

    def score(
        self,
        output: Sequence[str],
        reference: Sequence[Union[str, Sequence[str]]],
        **ignored_kwargs: Any,
    ) -> score_result.ScoreResult:
        """
        Calculate corpus-level BLEU for multiple candidates.

        Args:
            output: A sequence of candidate strings (one per sample).
            reference: A sequence of references, parallel to `output`. Each reference
                       item can be a single string or a sequence of strings.

        Returns:
            A `ScoreResult` with:
              - `value`: The corpus-level BLEU score (float).
              - `name`: The metric name.
              - `reason`: A short explanation (e.g. "Corpus-level BLEU...").

        Raises:
            MetricComputationError:
                - If a candidate or reference is empty or an invalid type.
                - If the number of candidates does not match the number of references.
        """
        if not isinstance(output, Sequence) or isinstance(
            output, (str, bytes, bytearray)
        ):
            raise MetricComputationError(
                "CorpusBLEU metric requires a sequence of strings for 'output', "
                f"got {type(output).__name__}"
            )
        if not isinstance(reference, Sequence) or isinstance(
            reference, (str, bytes, bytearray)
        ):
            raise MetricComputationError(
                "CorpusBLEU metric requires a sequence of references for 'reference', "
                f"got {type(reference).__name__}"
            )
        if len(output) != len(reference):
            raise MetricComputationError(
                "Mismatch: number of candidates != number of references (corpus BLEU)."
            )

        if not output:
            raise MetricComputationError("Candidate list is empty (corpus BLEU).")

        all_candidates: List[List[str]] = []
        all_references: List[List[List[str]]] = []

        for candidate_str, ref_item in zip(output, reference):
            if not isinstance(candidate_str, str):
                raise MetricComputationError(
                    "CorpusBLEU metric requires string 'output' items, "
                    f"got {type(candidate_str).__name__}"
                )
            if not candidate_str.strip():
                raise MetricComputationError("Candidate is empty (corpus BLEU).")

            candidate_tokens = candidate_str.lower().split()

            if isinstance(ref_item, str):
                # single reference
                if not ref_item.strip():
                    raise MetricComputationError("Reference is empty (corpus BLEU).")
                ref_lists = [ref_item.lower().split()]
            elif isinstance(ref_item, Sequence):
                # multiple references
                if not ref_item:
                    raise MetricComputationError("Reference is empty (corpus BLEU).")
                ref_lists = []
                for r_line in ref_item:
                    if not isinstance(r_line, str):
                        raise MetricComputationError(
                            "CorpusBLEU metric requires string 'reference' items, "
                            f"got {type(r_line).__name__}"
                        )
                    if not r_line.strip():
                        raise MetricComputationError(
                            "Encountered empty reference (corpus BLEU)."
                        )
                    ref_lists.append(r_line.lower().split())
            else:
                raise MetricComputationError(
                    "CorpusBLEU metric requires each 'reference' entry to be a string "
                    f"or a sequence of strings, got {type(ref_item).__name__}"
                )

            all_candidates.append(candidate_tokens)
            all_references.append(ref_lists)

        max_candidate_len = max(len(cand) for cand in all_candidates)
        used_weights = self._truncate_weights(max_candidate_len)
        smoothing_func = self._get_smoothing_func()

        try:
            with _suppress_bleu_warnings():
                bleu_val = nltk_bleu_score.corpus_bleu(
                    all_references,
                    all_candidates,
                    weights=used_weights,
                    smoothing_function=smoothing_func,
                )
        except ZeroDivisionError:
            bleu_val = 0.0

        return score_result.ScoreResult(
            value=bleu_val,
            name=self.name,
            reason=(
                f"Corpus-level BLEU (nltk, method={self.smoothing_method}): {bleu_val:.4f}"
            ),
        )
