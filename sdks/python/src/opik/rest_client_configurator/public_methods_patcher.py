import contextlib
import functools
import inspect
from typing import Any, Callable, Generator, Iterator


def _decorate_generator(
    method: Callable, decorator: Callable[[Callable], Callable]
) -> Callable:
    empty = object()

    @decorator
    def open_stream(*args: Any, **kwargs: Any) -> tuple[Generator, Any]:
        stream = method(*args, **kwargs)
        return stream, next(stream, empty)

    @functools.wraps(method)
    def wrapped(*args: Any, **kwargs: Any) -> Iterator[Any]:
        # Retrying after the first yield would replay chunks the caller already saw.
        stream, first = open_stream(*args, **kwargs)
        with contextlib.closing(stream):
            if first is not empty:
                yield first
                yield from stream

    return wrapped


def patch(instance: Any, decorator: Callable[[Callable], Callable]) -> None:
    attr_name: str
    for attr_name in dir(instance):
        attr_value = getattr(instance, attr_name)
        if callable(attr_value) and not attr_name.startswith("_"):
            if inspect.isgeneratorfunction(attr_value):
                decorated_method = _decorate_generator(attr_value, decorator)
            else:
                decorated_method = decorator(attr_value)
            setattr(instance, attr_name, decorated_method)
