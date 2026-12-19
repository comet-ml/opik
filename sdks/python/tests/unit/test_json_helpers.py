"""Both encoder modes, pinned, whichever encoder this machine happens to have.

`json_helpers` picks meteorjson at import time where a wheel exists. Tests that simply call
it would therefore assert one thing on a developer's laptop and another on a platform
with no wheel, which is the opposite of coverage. Every test here forces the mode it
means to exercise, so both branches run everywhere.
"""

import datetime
import enum
import importlib
import json
import sys
import uuid
import weakref

import pytest

from opik import json_helpers

try:
    import meteorjson
except (
    ImportError
):  # no wheel for this platform; only the standard-library branch exists
    meteorjson = None

# Deliberately NOT a module-level skip. The standard-library assertions are worth most
# on a platform with no meteorjson wheel, because there the standard library is the only
# encoder there is -- skipping the whole module when meteorjson is missing would drop that
# coverage exactly where it matters. Only the accelerated half stands down.
requires_meteorjson = pytest.mark.skipif(
    meteorjson is None, reason="meteorjson ships no wheel for this platform"
)


@pytest.mark.parametrize(
    "mode,accelerated_flag,expected",
    [("stdlib", False, b'{"v": 1}'), ("accelerated", True, b'{"v":1}')],
)
def test_dumps__forced_mode__matches_accelerated_flag(
    mode, accelerated_flag, expected, request
):
    request.getfixturevalue(mode)

    assert json_helpers.ACCELERATED is accelerated_flag
    assert json_helpers.dumps({"v": 1}, default=None, sort_keys=False) == expected


def flexible(value):
    if isinstance(value, datetime.datetime):
        return value.isoformat()
    raise TypeError(f"Object of type {type(value).__name__} is not JSON serializable")


# --------------------------------------------------------------------------- #
# what both modes must agree on
# --------------------------------------------------------------------------- #
VALUES = [
    pytest.param({"a": 1, "b": "x"}, id="flat"),
    pytest.param({"n": {"deep": [1, 2, {"x": "y"}]}}, id="nested"),
    pytest.param({"u": "héllo 🙂"}, id="unicode"),
    pytest.param({"f": 1.5, "t": True, "z": None}, id="scalars"),
    pytest.param({"e": {}, "l": [], "s": ""}, id="empty"),
    pytest.param({"big": 2**64}, id="int-beyond-meteorjson-range"),
    pytest.param({"neg": -(2**63) - 1}, id="negative-beyond-meteorjson-range"),
]


@pytest.mark.parametrize("value", VALUES)
@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__round_trips_in_both_modes(value, mode, request):
    request.getfixturevalue(mode)

    assert (
        json.loads(json_helpers.dumps(value, default=flexible, sort_keys=False))
        == value
    )


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__sort_keys__orders_keys(mode, request):
    request.getfixturevalue(mode)

    encoded = json_helpers.dumps({"b": 1, "a": 2}, default=None, sort_keys=True)

    assert list(json.loads(encoded)) == ["a", "b"]


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__without_sort_keys__keeps_insertion_order(mode, request):
    request.getfixturevalue(mode)

    encoded = json_helpers.dumps({"b": 1, "a": 2}, default=None, sort_keys=False)

    assert list(json.loads(encoded)) == ["b", "a"]


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__default_handles_what_the_encoder_cannot(mode, request):
    request.getfixturevalue(mode)
    when = datetime.datetime(2024, 1, 2, 3, 4, 5, tzinfo=datetime.timezone.utc)

    encoded = json_helpers.dumps({"when": when}, default=flexible, sort_keys=False)

    assert json.loads(encoded) == {"when": "2024-01-02T03:04:05+00:00"}, (
        "meteorjson renders datetime natively unless told to pass it through; if this "
        "returns '...05Z' the passthrough options were lost"
    )


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__unserialisable_value__raises_type_error(mode, request):
    request.getfixturevalue(mode)

    class Opaque:
        pass

    with pytest.raises(TypeError):
        json_helpers.dumps({"v": Opaque()}, default=flexible, sort_keys=False)


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
@pytest.mark.parametrize(
    "kind,value,expected", [(float, 1.25, 1.25), (tuple, (1, 2), [1, 2])]
)
def test_dumps__no_default__accepts_stdlib_native_subclasses(
    mode, kind, value, expected, request
):
    request.getfixturevalue(mode)

    class Native(kind):
        pass

    encoded = json_helpers.dumps({"v": Native(value)}, default=None, sort_keys=False)

    assert json.loads(encoded) == {"v": expected}


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__no_default__unserialisable_value_still_raises(mode, request):
    request.getfixturevalue(mode)

    class Opaque:
        pass

    with pytest.raises(TypeError):
        json_helpers.dumps({"v": Opaque()}, default=None, sort_keys=False)


# --------------------------------------------------------------------------- #
# the fallback: meteorjson's own refusal versus a failure inside `default`
# --------------------------------------------------------------------------- #
@pytest.mark.parametrize("sort_keys", [False, True])
def test_dumps__successful_conversion__skips_normalization(
    accelerated, monkeypatch, sort_keys
):
    def unexpected_decode(*args, **kwargs):
        pytest.fail("A successful accelerated encoding needs no JSON round trip")

    with monkeypatch.context() as patch:
        patch.setattr(json, "loads", unexpected_decode)
        encoded = json_helpers.dumps(
            {"when": datetime.datetime(2024, 1, 2)},
            default=flexible,
            sort_keys=sort_keys,
        )

    assert encoded == b'{"when":"2024-01-02T00:00:00"}'


@pytest.mark.parametrize("depth", [254, 255, 300])
def test_dumps__deep_default_chain__normalizes_fragment_separators(accelerated, depth):
    calls = 0

    def convert(node):
        nonlocal calls
        calls += 1
        return object() if calls < depth else {"a": [1, 2]}

    result = json_helpers.dumps({"x": [object()]}, default=convert, sort_keys=False)

    assert result == b'{"x":[{"a":[1,2]}]}'
    assert calls == depth


def test_dumps__integer_beyond_range__falls_back_without_calling_default(accelerated):
    """meteorjson refuses these before consulting `default`, so the retry must not either."""
    calls = []

    def counting(value):
        calls.append(value)
        raise TypeError("unreachable")

    encoded = json_helpers.dumps({"v": 2**64}, default=counting, sort_keys=False)

    assert json.loads(encoded) == {"v": 2**64}
    assert calls == [], "`default` has no say in an out-of-range integer"


_OPAQUE = object()


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
@pytest.mark.parametrize("sort_keys", [False, True])
@pytest.mark.parametrize(
    "value,extra,expected",
    [
        case
        for number in (42, 2**64, -(2**63) - 1)
        for case in (
            ([number, _OPAQUE, _OPAQUE], {}, [number, {"serial": 1}, {"serial": 2}]),
            ([_OPAQUE, number, _OPAQUE], {}, [{"serial": 1}, number, {"serial": 2}]),
            ([_OPAQUE, _OPAQUE, number], {}, [{"serial": 1}, {"serial": 2}, number]),
            (
                [_OPAQUE, _OPAQUE],
                {"number": number},
                [{"serial": 1, "number": number}, {"serial": 2, "number": number}],
            ),
        )
    ],
)
def test_dumps__integer_fallback__preserves_each_default_occurrence(
    mode, sort_keys, value, extra, expected, request
):
    request.getfixturevalue(mode)
    calls = []

    def counting(item):
        assert item is _OPAQUE
        calls.append(item)
        return {"serial": len(calls), **extra}

    encoded = json_helpers.dumps(value, default=counting, sort_keys=sort_keys)

    assert json.loads(encoded) == expected
    assert len(calls) == 2


@pytest.mark.parametrize("number", [42, 2**64])
def test_dumps__nested_and_direct_references__preserves_each_conversion(
    accelerated, number
):
    class Choice(enum.Enum):
        ITEM = _OPAQUE

    class Sequence(tuple):
        pass

    calls = []

    def convert(item):
        if isinstance(item, enum.Enum):
            return item.value
        if isinstance(item, Sequence):
            return list(item)
        assert item is _OPAQUE
        calls.append(item)
        return {"serial": len(calls)}

    value = [Choice.ITEM, _OPAQUE, Sequence((_OPAQUE,)), number]
    encoded = json_helpers.dumps(value, default=convert, sort_keys=False)

    assert json.loads(encoded) == [
        {"serial": 1},
        {"serial": 2},
        [{"serial": 3}],
        number,
    ]
    assert len(calls) == 3


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__integer_fallback__handles_defaults_only_stdlib_visits(mode, request):
    request.getfixturevalue(mode)
    opaque = object()
    identifier = uuid.UUID("12345678-1234-5678-1234-567812345678")

    class Choice(enum.Enum):
        FIRST = "first"

    calls = []

    def counting(value):
        calls.append(value)
        if value is opaque:
            return {"serial": sum(item is opaque for item in calls)}
        if isinstance(value, uuid.UUID):
            return str(value)
        if isinstance(value, enum.Enum):
            return value.value
        raise TypeError("unsupported")

    encoded = json_helpers.dumps(
        [identifier, Choice.FIRST, opaque, 2**64, opaque],
        default=counting,
        sort_keys=False,
    )

    assert json.loads(encoded) == [
        str(identifier),
        "first",
        {"serial": 1},
        2**64,
        {"serial": 2},
    ]
    assert sum(item is opaque for item in calls) == 2
    assert sum(item is identifier for item in calls) == 1
    assert sum(item is Choice.FIRST for item in calls) == 1


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__integer_fallback__preserves_later_default_exception(mode, request):
    request.getfixturevalue(mode)
    first, last = object(), object()
    calls = []
    error = ValueError("the caller's later error")

    def counting(value):
        calls.append(value)
        if value is last:
            raise error
        return "first"

    with pytest.raises(ValueError) as raised:
        json_helpers.dumps([first, 2**64, last], default=counting, sort_keys=False)

    assert raised.value is error
    assert calls == [first, last]


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__nested_default_results__preserves_opaque_leaves(mode, request):
    request.getfixturevalue(mode)

    class Leaf:
        def __deepcopy__(self, memo):
            raise AssertionError("encoding must not invoke deepcopy hooks")

    parent, leaf = object(), Leaf()
    calls = []

    def counting(value):
        calls.append(value)
        if value is parent:
            return {"children": [leaf, leaf]}
        assert value is leaf
        return {"serial": sum(item is leaf for item in calls)}

    encoded = json_helpers.dumps([parent, 2**64], default=counting, sort_keys=False)

    assert json.loads(encoded) == [
        {"children": [{"serial": 1}, {"serial": 2}]},
        2**64,
    ]
    assert calls == [parent, leaf, leaf]


@pytest.mark.parametrize("kind", ["dict", "list"])
def test_dumps__default_returns_builtin_subclass__keeps_native_iteration(
    kind, accelerated
):
    class Mapping(dict):
        def items(self):
            raise AssertionError("meteorjson does not call overridden items")

    class Sequence(list):
        def __iter__(self):
            raise AssertionError("meteorjson does not call overridden iteration")

    result = Mapping(answer=42) if kind == "dict" else Sequence([42])
    encoded = json_helpers.dumps(
        object(), default=lambda value: result, sort_keys=False
    )

    assert json.loads(encoded) == ({"answer": 42} if kind == "dict" else [42])


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__cyclic_default_result__still_rejects_cycle(mode, request):
    request.getfixturevalue(mode)
    cyclic = []
    cyclic.append(cyclic)

    calls = []

    def convert(value):
        calls.append(value)
        return cyclic

    value = object()
    with pytest.raises(ValueError, match="Circular reference"):
        json_helpers.dumps(value, default=convert, sort_keys=False)
    assert calls == [value]


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__deep_default_result__does_not_add_recursion_limit(mode, request):
    request.getfixturevalue(mode)
    nested = 0
    for _ in range(600):
        nested = [nested]

    encoded = json_helpers.dumps(
        [object(), 2**64], default=lambda value: nested, sort_keys=False
    )

    assert encoded == b"[" + b"[" * 600 + b"0" + b"]" * 600 + b", 18446744073709551616]"


@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
@pytest.mark.parametrize("depth", [1, 254, 255, 600])
def test_dumps__deep_default_chain__converts_each_occurrence_once(mode, depth, request):
    request.getfixturevalue(mode)

    class Node:
        def __init__(self, child):
            self.child = child

    value = 0
    for _ in range(depth):
        value = Node(value)
    calls = []

    def convert(node):
        calls.append(node)
        return node.child

    assert json_helpers.dumps(value, default=convert, sort_keys=False) == b"0"
    assert len(calls) == depth


@pytest.mark.parametrize("kind", [tuple, float])
@pytest.mark.parametrize("sort_keys", [False, True])
def test_dumps__integer_fallback__replays_stdlib_native_subclasses(
    kind, sort_keys, accelerated
):
    class Native(kind):
        pass

    value = Native()
    calls = []

    def convert(item):
        calls.append(item)
        return len(calls)

    payload = {"b": value, "a": value, "z": 2**64}
    result = json_helpers.dumps(payload, default=convert, sort_keys=sort_keys)

    expected = {"a": 1, "b": 2} if sort_keys else {"b": 1, "a": 2}
    assert json.loads(result) == {**expected, "z": 2**64}
    assert calls == [value, value]


@pytest.mark.parametrize("kind", [tuple, object])
@pytest.mark.parametrize(
    "first,second,expected",
    [(2, 10, {"10": 1, "2": 2}), (1.0, 0.0000979, {"9.79e-05": 1, "1.0": 2})],
)
def test_dumps__integer_fallback__replays_by_encoded_key_order(
    kind, first, second, expected, accelerated
):
    class Value(kind):
        pass

    value = Value()
    calls = []

    def convert(item):
        calls.append(item)
        return len(calls)

    payload = [{first: value, second: value}, 2**64]
    result = json_helpers.dumps(payload, default=convert, sort_keys=True)

    # The accelerator visits "10" before "2" and "0.0000979" before "1.0".
    assert json.loads(result) == [expected, 2**64]
    assert calls == [value, value]


@pytest.mark.parametrize("kind,key", [(str, "k"), (int, 1), (float, 1.5)])
def test_dumps__integer_fallback__does_not_rehash_keys(kind, key, accelerated):
    class Key(kind):
        rehash = False

        def __hash__(self):
            if self.rehash:
                raise AssertionError("JSON encoding must not rehash mapping keys")
            return super().__hash__()

    label = Key(key)
    payload = [{label: object()}, 2**64]
    label.rehash = True

    result = json_helpers.dumps(payload, default=lambda item: 42, sort_keys=True)

    assert json.loads(result) == [{str(key): 42}, 2**64]


def test_dumps__keeps_replacement_objects_alive_during_conversion(accelerated):
    class Node:
        def __init__(self, value):
            self.value = value

    replacements = []

    def convert(node):
        if node.value == 3:
            return sum(reference() is not None for reference in replacements)
        replacement = Node(node.value + 1)
        replacements.append(weakref.ref(replacement))
        return replacement

    assert json_helpers.dumps(Node(0), default=convert, sort_keys=False) == b"3"


@pytest.mark.parametrize("number", [42, 2**64])
@pytest.mark.parametrize("ready_after", [2, 254, 255, 256])
def test_dumps__default_returns_same_object__can_finish_conversion(
    number, ready_after, accelerated
):
    opaque = object()
    calls = []

    def convert(value):
        calls.append(value)
        return value if len(calls) < ready_after else {"serial": ready_after}

    encoded = json_helpers.dumps([opaque, number], default=convert, sort_keys=False)

    assert json.loads(encoded) == [{"serial": ready_after}, number]
    assert len(calls) == ready_after


def test_dumps__default_raises__propagates_the_callers_exception(accelerated):
    """Not meteorjson's paraphrase of it, which loses the type and the message."""

    class Sentinel(TypeError):
        pass

    class Opaque:
        pass

    def exploding(value):
        raise Sentinel("the caller's own message")

    with pytest.raises(Sentinel, match="the caller's own message"):
        json_helpers.dumps({"v": Opaque()}, default=exploding, sort_keys=False)


def test_dumps__default_raises__is_not_called_twice(accelerated):
    """The retry is for meteorjson's refusals only; `default` may have side effects."""
    calls = []

    class Opaque:
        pass

    def counting(value):
        calls.append(value)
        raise TypeError("no")

    with pytest.raises(TypeError):
        json_helpers.dumps({"v": Opaque()}, default=counting, sort_keys=False)

    assert len(calls) == 1, f"`default` ran {len(calls)} times, expected once"


# --------------------------------------------------------------------------- #
# where the two modes genuinely differ
# --------------------------------------------------------------------------- #
@pytest.mark.parametrize(
    "value", [float("nan"), float("inf"), float("-inf")], ids=["nan", "inf", "-inf"]
)
@requires_meteorjson
def test_dumps__non_finite_float__differs_by_encoder(value, monkeypatch):
    """Pinned because it is a real divergence, not because either side is wrong.

    The standard library emits `NaN`/`Infinity`, which no JSON parser is obliged to
    accept; meteorjson emits `null`. Neither is configurable. Nothing compares the two --
    a body is parsed by the backend and a digest never leaves the process -- but a
    value that changes shape deserves to fail loudly here if either side ever moves.
    """
    monkeypatch.setattr(json_helpers, "_meteorjson", meteorjson)
    accelerated_bytes = json_helpers.dumps({"v": value}, default=None, sort_keys=False)

    monkeypatch.setattr(json_helpers, "_meteorjson", None)
    stdlib_bytes = json_helpers.dumps({"v": value}, default=None, sort_keys=False)

    assert accelerated_bytes == b'{"v":null}'
    assert stdlib_bytes != accelerated_bytes


# --------------------------------------------------------------------------- #
# import-time state
# --------------------------------------------------------------------------- #
# The shared fixtures switch modes after import. Reload under a blocked import
# to exercise the `except ImportError` branch itself.
def _with_meteorjson_unavailable(probe):
    """Reload json_helpers with `import meteorjson` failing, run `probe` on it, restore.

    `probe` runs while the module is still in its fallback state and its result is what
    comes back: `importlib.reload` mutates the module in place and hands back the same
    object, so returning the module itself would hand the caller something the restore
    below has already put right again.
    """

    class Blocked:
        def find_spec(self, name, path=None, target=None):
            if name == "meteorjson":
                raise ImportError("no meteorjson wheel for this platform")
            return None

    blocker = Blocked()
    sys.meta_path.insert(0, blocker)
    saved = sys.modules.pop("meteorjson", None)
    try:
        return probe(importlib.reload(json_helpers))
    finally:
        sys.meta_path.remove(blocker)
        if saved is not None:
            sys.modules["meteorjson"] = saved
        importlib.reload(json_helpers)


@requires_meteorjson
def test_import__meteorjson_present__accelerated_is_true():
    assert json_helpers.ACCELERATED is True
    assert json_helpers._meteorjson is not None


def test_import__meteorjson_unavailable__falls_back_at_import_time():
    """The `except ImportError` branch, run for real rather than simulated."""
    accelerated, encoder = _with_meteorjson_unavailable(
        lambda module: (module.ACCELERATED, module._meteorjson)
    )

    assert accelerated is False
    assert encoder is None


def test_import__meteorjson_unavailable__still_encodes():
    """A platform with no wheel gets a working encoder, not a broken import."""
    encoded = _with_meteorjson_unavailable(
        lambda module: module.dumps({"b": 1, "a": 2}, default=None, sort_keys=True)
    )

    assert json.loads(encoded) == {"a": 2, "b": 1}


@requires_meteorjson
def test_import__restored_afterwards():
    """The helper must leave the module as it found it, or every later test lies."""
    _with_meteorjson_unavailable(lambda module: None)

    assert json_helpers.ACCELERATED is True
    assert json_helpers._meteorjson is not None


# --------------------------------------------------------------------------- #
# builtin subclasses, which `default` has no case for
# --------------------------------------------------------------------------- #
class _Str(str):
    pass


class _Int(int):
    pass


class _List(list):
    pass


class _Dict(dict):
    pass


SUBCLASSES = [
    pytest.param({"v": _Str("hello")}, {"v": "hello"}, id="str-subclass"),
    pytest.param({"v": _Int(7)}, {"v": 7}, id="int-subclass"),
    pytest.param({"v": _List([1, 2])}, {"v": [1, 2]}, id="list-subclass"),
    pytest.param({"v": _Dict({"a": 1})}, {"v": {"a": 1}}, id="dict-subclass"),
]


@pytest.mark.parametrize("value, expected", SUBCLASSES)
@pytest.mark.parametrize("mode", ["stdlib", "accelerated"])
def test_dumps__builtin_subclass__serialises_as_its_builtin(
    value, expected, mode, request
):
    """A subclass of str/int/list/dict must encode as the builtin it derives from.

    `OPT_PASSTHROUGH_SUBCLASS` would route these to `default`, which has no case for
    them and raises -- failing an upload the standard library accepts. This is the
    assertion that keeps that option off.
    """
    request.getfixturevalue(mode)

    assert (
        json.loads(json_helpers.dumps(value, default=flexible, sort_keys=False))
        == expected
    )


@pytest.mark.parametrize("value, expected", SUBCLASSES)
def test_dumps__builtin_subclass__default_is_never_consulted(
    value, expected, accelerated
):
    """Both encoders handle these natively; reaching `default` at all is the bug."""

    def explode(unencodable):
        raise AssertionError(
            f"`default` must not see {type(unencodable).__name__}; it has no case for it"
        )

    assert (
        json.loads(json_helpers.dumps(value, default=explode, sort_keys=False))
        == expected
    )
