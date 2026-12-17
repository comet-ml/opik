import json
import math
import types
import typing

from opik.api_objects.prompt.base_prompt import BasePrompt
from opik.rest_api.types.prompt_version_detail import PromptVersionDetail

SUPPORTED_PRIMITIVE_TYPES = (str, int, float, bool)

_PYTHON_TO_BACKEND_TYPE: typing.Dict[type, str] = {
    str: "string",
    int: "integer",
    float: "float",
    bool: "boolean",
}

_BACKEND_TO_PYTHON_TYPE: typing.Dict[str, type] = {
    v: k for k, v in _PYTHON_TO_BACKEND_TYPE.items()
}


def backend_type_to_python_type(backend_type: str) -> typing.Optional[type]:
    return _BACKEND_TO_PYTHON_TYPE.get(backend_type)


def unwrap_optional(py_type: typing.Any) -> typing.Optional[typing.Any]:
    """Return the inner type of Optional[T] (i.e. Union[T, None]), or None if not Optional."""
    if typing.get_origin(py_type) in (typing.Union, types.UnionType):
        args = [a for a in typing.get_args(py_type) if a is not type(None)]
        if len(args) == 1:
            return args[0]
    return None


def is_prompt_type(py_type: typing.Any) -> bool:
    return isinstance(py_type, type) and issubclass(py_type, BasePrompt)


def is_prompt_version_type(py_type: typing.Any) -> bool:
    return py_type is PromptVersionDetail


def is_supported_type(py_type: typing.Any) -> bool:
    inner = unwrap_optional(py_type)
    if inner is not None:
        return is_supported_type(inner)
    if py_type in SUPPORTED_PRIMITIVE_TYPES:
        return True
    if is_prompt_type(py_type):
        return True
    if is_prompt_version_type(py_type):
        return True
    origin = typing.get_origin(py_type)
    if origin is list:
        args = typing.get_args(py_type)
        return len(args) == 1 and args[0] in SUPPORTED_PRIMITIVE_TYPES
    if origin is dict:
        args = typing.get_args(py_type)
        return (
            len(args) == 2 and args[0] is str and args[1] in SUPPORTED_PRIMITIVE_TYPES
        )
    return False


def python_type_to_backend_type(py_type: typing.Any) -> str:
    inner = unwrap_optional(py_type)
    if inner is not None:
        return python_type_to_backend_type(inner)
    if py_type in _PYTHON_TO_BACKEND_TYPE:
        return _PYTHON_TO_BACKEND_TYPE[py_type]
    if is_prompt_type(py_type):
        return "prompt"
    if is_prompt_version_type(py_type):
        return "prompt_commit"
    origin = typing.get_origin(py_type)
    if origin in (list, dict):
        return "string"
    raise TypeError(f"Unsupported type: {py_type}")


def python_value_to_backend_value(
    value: typing.Any, py_type: typing.Any
) -> typing.Optional[str]:
    if value is None:
        return None
    inner = unwrap_optional(py_type)
    if inner is not None:
        py_type = inner
    if py_type is bool:
        return "true" if value else "false"
    if py_type in (int, float):
        return str(value)
    if py_type is str:
        return value
    if is_prompt_type(py_type):
        return value.commit
    if is_prompt_version_type(py_type):
        return value.commit
    origin = typing.get_origin(py_type)
    if origin in (list, dict):
        return json.dumps(value)
    raise TypeError(f"Unsupported type: {py_type}")


def python_value_to_metadata_value(
    value: typing.Any, py_type: typing.Any
) -> typing.Any:
    if is_prompt_type(py_type) or is_prompt_version_type(py_type):
        return python_value_to_backend_value(value, py_type)
    return value


def backend_value_to_python_value(
    value: typing.Any,
    py_type: typing.Any,
) -> typing.Any:
    if value is None:
        return None

    inner = unwrap_optional(py_type)
    if inner is not None:
        py_type = inner

    if py_type is bool:
        if isinstance(value, bool):
            return value
        return str(value).lower() in ("true", "1", "yes")

    if py_type is int:
        if isinstance(value, bool):
            raise TypeError("Cannot cast bool to int")
        if isinstance(value, int):
            return value
        if isinstance(value, str):
            # Parsed as an int first: float() rounds integers above 2**53, so
            # "9007199254740993" would come back as 9007199254740992.
            try:
                return int(value)
            except ValueError:
                pass
        try:
            f = float(value)  # type: ignore[arg-type]
        except (ValueError, TypeError):
            raise TypeError(f"Cannot cast {value!r} to int")
        if not math.isfinite(f):
            raise TypeError(f"Cannot cast {value!r} to int: not a finite number")
        if not f.is_integer():
            raise TypeError(f"Cannot cast {value!r} to int: not a whole number")
        return int(f)

    if py_type is float:
        return float(value) if not isinstance(value, float) else value

    if py_type is str:
        return str(value)

    if is_prompt_type(py_type):
        return str(value)

    if is_prompt_version_type(py_type):
        return str(value)

    origin = typing.get_origin(py_type)
    if origin in (list, dict):
        if isinstance(value, str):
            return json.loads(value)
        return value

    raise TypeError(f"Unsupported type: {py_type}")
