import abc
import logging
from typing import Any, Dict, Optional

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

    def __init__(self, max_depth: int = 10, anonymize_dict_keys: bool = False):
        """Initialize the Anonymizer with depth limiting.

        Args:
            max_depth: Maximum recursion depth to prevent infinite loops when
                      processing deeply nested or circular data structures.
                      Defaults to 10.
            anonymize_dict_keys: Also pass string dictionary keys through
                      ``anonymize_text()``, so personal data used as a key
                      (for example a mapping from e-mail to score) is redacted.
                      Off by default because broad rules would also rename
                      ordinary keys (``\\d+`` turns ``"level1"`` into
                      ``"level***"``). Keys that redact to the same text are
                      kept apart with a numeric suffix.
        """
        self.max_depth = max_depth
        self.anonymize_dict_keys = anonymize_dict_keys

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
            # Keys are anonymized whenever the option is on, even at the depth
            # limit: a value there is replaced by the placeholder, and its key
            # must not be left readable next to it.
            anonymize_keys = self.anonymize_dict_keys
            result: Dict[Any, Any] = {}
            for key, value in data.items():
                new_value = self._recursive_anonymize(
                    value,
                    depth + 1,
                    field_name=f"{field_name}.{key}",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                new_key = key
                if anonymize_keys and isinstance(key, str):
                    new_key = _unique_key(
                        self.anonymize_text(
                            key, field_name=f"{field_name}.{key}", **kwargs
                        ),
                        result,
                    )
                result[new_key] = new_value
            return result
        elif isinstance(data, (list, tuple)):
            fields = getattr(data, "_fields", None) if isinstance(data, tuple) else None
            make = getattr(type(data), "_make", None) if fields is not None else None
            if fields is not None and callable(make):
                items = [
                    self._recursive_anonymize(
                        item,
                        depth + 1,
                        field_name=f"{field_name}.{field}",
                        _depth_warning=_depth_warning,
                        **kwargs,
                    )
                    for field, item in zip(fields, data)
                ]
                return make(items)
            items = [
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=f"{field_name}.{i}",
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for i, item in enumerate(data)
            ]
            return items if isinstance(data, list) else tuple(items)
        elif isinstance(data, (set, frozenset)):
            items = [
                self._recursive_anonymize(
                    item,
                    depth + 1,
                    field_name=field_name,
                    _depth_warning=_depth_warning,
                    **kwargs,
                )
                for item in data
            ]
            return set(items) if isinstance(data, set) else frozenset(items)
        else:
            return data


def _unique_key(key: str, existing: Dict[Any, Any]) -> str:
    """Keep keys distinct when several of them anonymize to the same text,
    e.g. two different e-mail addresses that both become ``[EMAIL]``."""
    if key not in existing:
        return key
    suffix = 2
    while f"{key} ({suffix})" in existing:
        suffix += 1
    return f"{key} ({suffix})"
