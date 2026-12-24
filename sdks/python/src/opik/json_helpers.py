"""JSON encoding for the SDK, and the one place that decides which encoder runs.

`meteorjson` is an optional accelerator. It encodes several times faster than the
standard library but publishes wheels for a narrower set of platforms -- no PyPy,
GraalPy, s390x, ppc64le, riscv64 or wasm -- so `setup.py` marks the dependency to the
platforms that have one and this module makes its absence a non-event. Nothing else in
the SDK needs to know which encoder answered.

It is a fork of `orjson`, keeping that project's 3.13 API, and it is imported by name
rather than through meteorjson's `orjson` compatibility shim so that nothing here reads
from upstream. `orjson` 3.10.6 through 3.13.0 write past the end of their output buffer
on deeply nested arrays, because the checks guarding those writes are `debug_assert!`
and so compiled out of the release wheels; upstream has shipped no fix. This module
encodes dataset items and experiment records, whose nesting is chosen by whoever wrote
the data, so that path is reachable here. Do not restore `import orjson`, and do not
widen the pin to a release that is not known to carry the fix.

The two encoders do not produce identical bytes: the standard library renders a float
below 1e-4 as `9.79e-05` where meteorjson writes `0.0000979`, and neither is configurable.
That is fine for both callers here, because neither compares bytes across processes --
a request body is read by the backend as JSON, and a content digest never leaves the
process that computed it (`Dataset` rebuilds `_hashes` by streaming items down and
hashing them locally). Within one process a single encoder answers every call, so a
digest is always compared against digests made the same way.
"""

import datetime
import enum
import json
import uuid
from typing import Any, Callable, Optional

try:
    import meteorjson as _meteorjson

    _BASE_OPTIONS = (
        # What `json.dumps` does with int/float/None mapping keys, which meteorjson refuses
        # outright without it.
        _meteorjson.OPT_NON_STR_KEYS
        # meteorjson renders datetime/date/time and dataclasses itself, and a type it
        # renders natively never reaches `default`. That would quietly replace the
        # SDK's own encoding -- a datetime would go out as `...05Z` where every
        # previous release sent `...05+00:00`. Passing them through keeps one encoder
        # of record for these two: the SDK's, which handles both.
        | _meteorjson.OPT_PASSTHROUGH_DATETIME
        | _meteorjson.OPT_PASSTHROUGH_DATACLASS
        # OPT_PASSTHROUGH_SUBCLASS is deliberately NOT set. `encode_flexible` has no
        # case for a subclass of str/int/list/dict, so passing one through reaches its
        # final `raise` and fails an upload that works today -- the standard library
        # serialises them as their builtin form. Letting meteorjson do the same is what
        # keeps the two encoders agreeing.
    )
    _SORTED_OPTIONS = _BASE_OPTIONS | _meteorjson.OPT_SORT_KEYS
except ImportError:  # pragma: no cover - no meteorjson wheel on this platform
    _meteorjson = None  # type: ignore[assignment]
    _BASE_OPTIONS = 0
    _SORTED_OPTIONS = 0


#: Whether the fast encoder is in use. For diagnostics; behaviour does not depend on it.
ACCELERATED: bool = _meteorjson is not None


def supports_mapping_key(key: Any) -> bool:
    """Whether the active encoder accepts this kind of mapping key."""
    if key is None or isinstance(key, (str, int, float)):
        return True
    return _meteorjson is not None and isinstance(
        key, (enum.Enum, datetime.date, datetime.time, uuid.UUID)
    )


def _replay_conversions(
    value: Any,
    snapshots: dict[int, list[bytes]],
    sort_keys: bool,
    default: Callable[[Any], Any],
) -> Any:
    """Replay each occurrence in the accelerator's visit order before retrying.

    The stdlib would bypass its default hook for float and tuple subclasses
    and even revisit a tuple's already converted children. Stop walking as
    soon as all snapshots are consumed, leaving new values to the stdlib.
    """
    active: set[int] = set()

    def plain_key(key: Any) -> Any:
        # Copy the same primitive keys the stdlib reads, without invoking a
        # subclass's hash or conversion hooks when building the replay dict.
        if isinstance(key, str):
            return str.__str__(key)
        if isinstance(key, int) and not isinstance(key, bool):
            return int.__int__(key)
        if isinstance(key, float):
            return float.__float__(key)
        return key

    def encoded_key(pair: tuple[Any, Any]) -> str:
        key = pair[0]
        if isinstance(key, str):
            return key
        # Use the accelerator's spelling, including for small floats.
        try:
            encoded = _meteorjson.dumps({key: None}, option=_BASE_OPTIONS)
        except TypeError:
            # An unsupported key never got as far as a conversion. Leave
            # acceptance of the original key to the stdlib on retry.
            return ""
        return next(iter(json.loads(encoded)))

    def restore(item: Any) -> Any:
        if not snapshots:
            return item
        identity = id(item)
        if identity in snapshots:
            encoded = snapshots[identity].pop()
            if not snapshots[identity]:
                del snapshots[identity]
            return json.loads(encoded)
        # meteorjson walks an enum's value. The stdlib calls default on
        # the enum first, and the result can contain visited objects.
        unwrap_enum = isinstance(item, enum.Enum) and not isinstance(
            item, (str, int, float)
        )
        if not unwrap_enum and not isinstance(item, (dict, list, tuple)):
            return item
        if identity in active:
            raise ValueError("Circular reference detected")
        active.add(identity)
        if unwrap_enum:
            result: Any = restore(default(item))
        elif isinstance(item, dict):
            # With sorted keys, meteorjson visits "10" before "2" even for
            # integer keys. The stdlib sorts the original numbers instead.
            pairs = ((plain_key(key), member) for key, member in item.items())
            result = {}
            for key, member in sorted(pairs, key=encoded_key) if sort_keys else pairs:
                result[key] = restore(member)
        else:
            result = []
            for member in item:
                result.append(restore(member))
        active.remove(identity)
        return result

    return restore(value)


# meteorjson accepts 255 nested default calls and rejects the 256th.
_MAX_DEFAULT_DEPTH = 255


class _Encoder:
    def __init__(self, default: Optional[Callable[[Any], Any]], sort_keys: bool):
        self.default = default
        self.sort_keys = sort_keys
        self.options = _SORTED_OPTIONS if sort_keys else _BASE_OPTIONS
        self.needs_normalization = False

    def _convert(self, item: Any, depth: int) -> bytes:
        assert self.default is not None
        result = self.default(item)
        # Follow same-type replacements without holding an encoder frame per call.
        # Keep intermediate objects alive while later conversions run.
        replacements: list[Any] = []
        while depth < _MAX_DEFAULT_DEPTH and type(result) is type(item):
            replacements.append(result)
            depth += 1
            result = self.default(result)
        if depth >= _MAX_DEFAULT_DEPTH:
            # The standard library takes over as meteorjson would refuse a deeper chain.
            self.needs_normalization = True
            return json.dumps(
                result, default=self.default, sort_keys=self.sort_keys
            ).encode("utf-8")
        return self.encode(result, depth)

    def encode(self, value: Any, depth: int = 0) -> bytes:
        # Each nested encode can retry independently. Only replay its own conversions.
        converted: dict[int, tuple[Any, list[bytes]]] = {}
        raised_by_default: list[BaseException] = []

        def guarded_default(item: Any) -> Any:
            if self.default is None:
                # The stdlib accepts float and tuple subclasses natively. For
                # hashes, encode their readback as ordinary floats and lists.
                self.needs_normalization = self.sort_keys
                raise TypeError(
                    f"Object of type {type(item).__name__} is not JSON serializable"
                )
            try:
                encoded = self._convert(item, depth + 1)
            except BaseException as exception:
                # meteorjson reports both its own refusal and a failed default as
                # TypeError, replacing the caller's exception with a generic message.
                raised_by_default.append(exception)
                raise
            # Capture mutable results as bytes, once per occurrence. Hold the
            # original too, so its identity cannot be reused during this encode.
            identity = id(item)
            if identity not in converted:
                converted[identity] = (item, [])
            converted[identity][1].append(encoded)
            return _meteorjson.Fragment(encoded)

        try:
            return _meteorjson.dumps(
                value, default=guarded_default, option=self.options
            )
        except TypeError:
            if raised_by_default:
                raise raised_by_default[0]
            # meteorjson refuses integers outside -2**63 .. 2**64-1 before
            # consulting default, so the stdlib must retry the whole value.
            if depth or converted:
                self.needs_normalization = True
            if converted and self.default is not None:
                snapshots = {
                    key: list(reversed(results))
                    for key, (_, results) in converted.items()
                }
                value = _replay_conversions(
                    value, snapshots, self.sort_keys, self.default
                )
            return json.dumps(
                value, default=self.default, sort_keys=self.sort_keys
            ).encode("utf-8")


def dumps(
    value: Any,
    *,
    default: Optional[Callable[[Any], Any]],
    sort_keys: bool,
) -> bytes:
    """Encode one value as UTF-8 JSON bytes.

    `default` receives whatever the encoder cannot represent and is expected to return
    something it can, or raise; pass None where the caller wants the encoder's own
    refusal. `sort_keys` orders mapping keys, which a caller needs when the bytes are
    hashed rather than sent.

    Both are required, and keyword-only so a call site cannot be misread. This is
    internal and its two callers want opposite things -- the wire path wants the
    flexible encoder and insertion order, the digest path wants sorted keys -- so a
    default here would quietly decide for whichever call site forgot to say. Defaults
    belong further up, where a user or a config source sets them.
    """
    if _meteorjson is None:
        return json.dumps(value, default=default, sort_keys=sort_keys).encode("utf-8")

    encoder = _Encoder(default, sort_keys)
    encoded = encoder.encode(value)
    if not encoder.needs_normalization:
        return encoded

    # After a stdlib fallback, use the encoder that would handle the JSON-native
    # readback so typed dataset items and their stored form hash the same way.
    normalized = json.loads(encoded)
    try:
        return _meteorjson.dumps(normalized, option=encoder.options)
    except TypeError:
        return json.dumps(normalized, sort_keys=sort_keys).encode("utf-8")


def loads(data: Any) -> Any:
    """Parse JSON from bytes or str, using meteorjson where it is installed."""
    if _meteorjson is not None:
        return _meteorjson.loads(data)
    return json.loads(data)
