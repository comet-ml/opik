import abc
import logging
from typing import Any, Optional

from . import anonymizer

logger = logging.getLogger(__name__)

MAX_DEPTH_PLACEHOLDER = "[max depth reached]"


class RecursiveAnonymizer(anonymizer.Anonymizer):
    """Abstract base class for anonymizing sensitive data in various data structures.

    This class provides a framework for recursively anonymizing text content within
    nested data structures such as dictionaries, lists, tuples, sets, and strings.
    Subclasses must implement the anonymize_text() method to define the specific
    anonymization logic.

    Elements of unordered sets and frozensets are visited with a deterministic
    ``*`` path segment (``f"{field_name}.*"``) rather than iteration-order
    indices. Standard set semantics apply to the anonymized output, so distinct
    elements that anonymize to the same value collapse into a single element.
    """

    def __init__(self, max_depth: int = 10):
        """Initialize the Anonymizer with depth limiting.

        Args:
            max_depth: Maximum recursion depth to prevent infinite loops when
                      processing deeply nested or circular data structures.
                      Defaults to 10.
        """
        self.max_depth = max_depth

    def anonymize(
        self, data: anonymizer.AnonymizerDataType, **kwargs: Any
    ) -> anonymizer.AnonymizerDataType:
        return self._recursive_anonymize(
            data,
            _depth_warning=[False],
            **kwargs,
        )

    @abc.abstractmethod
    def anonymize_text(self, data: str, **kwargs: Any) -> str:
        pass

    def _recursive_anonymize(
        self,
        data: anonymizer.AnonymizerDataType,
        depth: int = 0,
        field_name: Optional[str] = None,
        _depth_warning: Optional[list] = None,
        **kwargs: Any,
    ) -> anonymizer.AnonymizerDataType:
        if depth >= self.max_depth:
            # Never return the raw subtree here: it may contain PII, and this
            # method's contract is that only anonymized data reaches Opik.
            # Warn once per top-level call, not once per capped subtree.
            if _depth_warning is not None and not _depth_warning[0]:
                logger.warning(
                    "Anonymizer reached max_depth=%d; replacing the remaining "
                    "subtree with %r so it is not stored raw. Raise max_depth "
                    "if this payload is legitimate.",
                    self.max_depth,
                    MAX_DEPTH_PLACEHOLDER,
                )
                _depth_warning[0] = True
            return MAX_DEPTH_PLACEHOLDER

        if field_name is None:
            field_name = ""

        if isinstance(data, str):
            return self.anonymize_text(data, field_name=field_name, **kwargs)
        elif isinstance(data, dict):
            return {
                key: self._recursive_anonymize(
                    value,
                    depth + 1,
                    field_name=f"{field_name}.{key}",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for key, value in data.items()
            }
        elif isinstance(data, list):
            return [
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=f"{field_name}.{i}",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for i, item in enumerate(data)
            ]
        elif isinstance(data, tuple):
            if hasattr(data, "_fields") and callable(
                getattr(type(data), "_make", None)
            ):
                return type(data)._make(  # type: ignore[attr-defined]
                    self._recursive_anonymize(
                        item,
                        depth + 1,
                        field_name=f"{field_name}.{name}",
                        _depth_warning=_depth_warning,
                        **kwargs,
                    )
                    for name, item in zip(data._fields, data)  # type: ignore[attr-defined]
                )
            return tuple(
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=f"{field_name}.{i}",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for i, item in enumerate(data)
            )
        elif isinstance(data, set):
            return {
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=f"{field_name}.*",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for item in data
            }
        elif isinstance(data, frozenset):
            return frozenset(
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=f"{field_name}.*",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for item in data
            )
        else:
            return data
