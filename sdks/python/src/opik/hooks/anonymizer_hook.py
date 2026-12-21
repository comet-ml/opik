import itertools
import threading
from typing import Dict, List, Tuple

from opik.anonymizer import anonymizer


# holder for a global list of anonymizers
_anonymizers: List[anonymizer.Anonymizer] = []

# A number per anonymizer, growing in the order they are registered, so data that
# was anonymized earlier gets only the anonymizers registered since. The objects
# are held here so that their ids are not reused while numbered.
_numbers: Dict[int, Tuple[int, anonymizer.Anonymizer]] = {}
_next_number = itertools.count(1)
_numbers_lock = threading.Lock()


def add_anonymizer(anonymizer_hook: anonymizer.Anonymizer) -> None:
    """Register a new anonymizer to be applied to all sensitive data logged by Opik."""
    _anonymizers.append(anonymizer_hook)
    get_numbered_anonymizers()


def clear_anonymizers() -> None:
    """Clear all registered anonymizers."""
    _anonymizers.clear()
    with _numbers_lock:
        _numbers.clear()


def has_anonymizers() -> bool:
    """Check if any anonymizers have been registered."""
    return len(_anonymizers) > 0


def get_anonymizers() -> List[anonymizer.Anonymizer]:
    """Get a list of all registered anonymizers."""
    return _anonymizers


def apply_anonymizers(
    data: anonymizer.AnonymizerDataType,
) -> anonymizer.AnonymizerDataType:
    """Apply all registered anonymizers to the given data."""
    for anonymizer_ in _anonymizers:
        data = anonymizer_.anonymize(data)
    return data


def get_numbered_anonymizers() -> List[Tuple[int, anonymizer.Anonymizer]]:
    """A snapshot of the registered anonymizers, each with its registration number."""
    with _numbers_lock:
        numbered = []
        for anonymizer_ in list(_anonymizers):
            entry = _numbers.get(id(anonymizer_))
            if entry is None:
                entry = (next(_next_number), anonymizer_)
                _numbers[id(anonymizer_)] = entry
            numbered.append(entry)
        return numbered
