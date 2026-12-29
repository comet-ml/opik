import threading
from typing import List, Tuple

from opik.anonymizer import anonymizer


# holder for a global list of anonymizers
_anonymizers: List[anonymizer.Anonymizer] = []

# Each registration is numbered by its position plus the number of registrations
# cleared before it, so numbers only grow and data anonymized earlier gets only the
# registrations made since, including a second registration of the same object.
_cleared_count = 0
_lock = threading.Lock()


def add_anonymizer(anonymizer_hook: anonymizer.Anonymizer) -> None:
    """Register a new anonymizer to be applied to all sensitive data logged by Opik."""
    with _lock:
        _anonymizers.append(anonymizer_hook)


def clear_anonymizers() -> None:
    """Clear all registered anonymizers."""
    global _cleared_count
    with _lock:
        _cleared_count += len(_anonymizers)
        _anonymizers.clear()


def has_anonymizers() -> bool:
    """Check if any anonymizers have been registered."""
    return len(_anonymizers) > 0


def get_anonymizers() -> List[anonymizer.Anonymizer]:
    """Get a list of all registered anonymizers."""
    # a copy: changing the registry goes through add_anonymizer and clear_anonymizers
    with _lock:
        return list(_anonymizers)


def apply_anonymizers(
    data: anonymizer.AnonymizerDataType,
) -> anonymizer.AnonymizerDataType:
    """Apply all registered anonymizers to the given data."""
    for anonymizer_ in _anonymizers:
        data = anonymizer_.anonymize(data)
    return data


def get_numbered_anonymizers() -> List[Tuple[int, anonymizer.Anonymizer]]:
    """A snapshot of the registered anonymizers, each with its registration number."""
    with _lock:
        return [
            (_cleared_count + position, anonymizer_)
            for position, anonymizer_ in enumerate(_anonymizers, start=1)
        ]
