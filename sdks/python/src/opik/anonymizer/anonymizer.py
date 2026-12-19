import abc
from typing import Any, Dict, FrozenSet, List, Set, Tuple, Union

AnonymizerDataType = Union[
    Dict[str, Any], str, List[Any], Tuple[Any, ...], Set[Any], FrozenSet[Any]
]


class Anonymizer(abc.ABC):
    """Abstract base class for anonymizing sensitive data in various data structures."""

    @abc.abstractmethod
    def anonymize(self, data: AnonymizerDataType, **kwargs: Any) -> AnonymizerDataType:
        pass
