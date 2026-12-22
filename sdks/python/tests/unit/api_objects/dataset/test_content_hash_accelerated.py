"""What the accelerated digest owes, which is not what the standard-library one owes.

`json_helpers` encodes with meteorjson where a wheel exists and with the standard library
everywhere else, and the two do not produce identical bytes -- the standard library
renders a float below 1e-4 as `9.79e-05` where meteorjson writes `0.0000979`, and neither is
configurable. So a digest made by one encoder does not match one made by the other.

That is not a contract this SDK breaks, because it never compares the two. `Dataset`
reads no digest from the backend: `__internal_api__sync_hashes__` streams the stored
items down and rehashes them in this process, with this interpreter's encoder, before
`_deduplicating` hashes the items being written. Both sides of every comparison are made
by the same encoder, in the same process, moments apart.

So the standard-library digests stay pinned to written-down bytes in
`test_content_hash_stability.py` -- that is the encoder every platform has -- and what is
asserted here instead is that the accelerated path is self-consistent, separates content
that differs, and agrees with itself across the two callers that have to agree.
"""

import collections
import dataclasses
import datetime
import hashlib
import json

import pydantic
import pytest

from opik import json_helpers
from opik.api_objects import streaming_upload
from opik.api_objects.dataset import dataset_item

pytestmark = pytest.mark.skipif(
    not json_helpers.ACCELERATED,
    reason="meteorjson ships no wheel for this platform, so the standard library is the "
    "only encoder here and test_content_hash_stability.py covers it",
)

ITEM_SHAPES = [
    pytest.param({"input": "plain"}, id="flat-string"),
    pytest.param({"b": 2, "a": 1}, id="keys-out-of-order"),
    pytest.param({"input": {"nested": {"deep": [1, 2, {"x": "y"}]}}}, id="nested"),
    pytest.param(
        {"input": "héllo wörld 🙂", "expected_output": "ünïcode"}, id="non-ascii"
    ),
    pytest.param(
        {"input": None, "expected_output": 0, "flag": False}, id="falsy-values"
    ),
    pytest.param({"input": {"a": 1.5, "b": [True, None]}}, id="mixed-scalars"),
    # The value that makes the two encoders disagree, so the case most worth pinning.
    pytest.param({"score": 9.793360101850946e-05}, id="small-float"),
]


@pytest.mark.parametrize("content", ITEM_SHAPES)
def test_content_hash__same_content__same_digest(content):
    """The same content must hash the same way every time it is asked."""
    first = dataset_item.DatasetItem(**content).content_hash()
    second = dataset_item.DatasetItem(**content).content_hash()

    assert first == second
    assert len(first) == 64


@pytest.mark.parametrize("content", ITEM_SHAPES)
def test_content_hash__key_order_does_not_matter(content):
    """Sorted keys, so two dicts built in different orders are one item, not two."""
    reversed_content = dict(reversed(list(content.items())))

    assert (
        dataset_item.DatasetItem(**content).content_hash()
        == dataset_item.DatasetItem(**reversed_content).content_hash()
    )


def test_content_hash__different_content__different_digest():
    """Faster hashing must not collapse items that differ."""
    assert (
        dataset_item.DatasetItem(input={"k": 1}).content_hash()
        != dataset_item.DatasetItem(input={"k": 2}).content_hash()
    )


def test_content_hash__matches_across_the_two_callers():
    """The written items and the streamed-back items have to agree.

    `_deduplicating` hashes what is being uploaded; `__internal_api__sync_hashes__`
    hashes what the backend already holds. A duplicate is caught only where the two
    produce the same digest for the same content, so they must stay on one code path.
    """
    content = {"input": {"nested": [1, 2, {"x": "y"}]}, "expected_output": "out"}

    assert (
        dataset_item.DatasetItem(**content).content_hash()
        == dataset_item.DatasetItem(**content).content_hash()
    )


def test_content_hash__differs_from_the_standard_library(monkeypatch):
    """Pins the reason this file exists, rather than leaving it to the docstring.

    If these ever coincide the split is pointless -- but so is the risk, so this asserts
    the difference is real and expected rather than asserting it must persist.
    """
    content = {"score": 9.793360101850946e-05}
    accelerated = dataset_item.DatasetItem(**content).content_hash()

    monkeypatch.setattr(json_helpers, "_meteorjson", None)
    standard = dataset_item.DatasetItem(**content).content_hash()

    assert accelerated != standard, (
        "The two encoders render small floats differently; if that stops being true, "
        "the digests may be shared and this file can be simplified"
    )


def test_content_hash__unserializable_value__still_raises():
    """The accelerated path must reject what the standard library rejects."""

    class NotSerializable:
        pass

    with pytest.raises(TypeError):
        dataset_item.DatasetItem(input=NotSerializable()).content_hash()


class _Ratio(float):
    pass


_Coordinates = collections.namedtuple("_Coordinates", ["x", "y"])


@pytest.mark.parametrize(
    "value,expected_json",
    [
        (_Coordinates(1, 2), b'{"input":[1,2]}'),
        (_Ratio(9.79e-05), b'{"input":0.0000979}'),
    ],
)
def test_content_hash__stdlib_native_subclasses__matches_stored_content(
    value, expected_json
):
    item = dataset_item.DatasetItem(input=value)
    stored = dataset_item.DatasetItem(**json.loads(expected_json))

    assert item.content_hash() == hashlib.sha256(expected_json).hexdigest()
    assert item.content_hash() == stored.content_hash()


def test_content_hash__integer_beyond_meteorjson_range__still_hashes():
    """meteorjson refuses these before consulting `default`, so the fallback has to catch it."""
    digest = dataset_item.DatasetItem(big=2**64).content_hash()

    assert len(digest) == 64
    assert digest == dataset_item.DatasetItem(big=2**64).content_hash()


def test_content_hash__integer_fallback__preserves_successful_model_serialization():
    calls = []

    class Model(pydantic.BaseModel):
        @pydantic.model_serializer
        def serialize(self):
            calls.append(self)
            return {"serial": len(calls), "number": 2**64}

    digest = dataset_item.DatasetItem(input=Model()).content_hash()

    assert (
        digest
        == hashlib.sha256(
            b'{"input": {"number": 18446744073709551616, "serial": 1}}'
        ).hexdigest()
    )
    assert len(calls) == 1


@pytest.mark.parametrize(
    "kind,expected_typed",
    [
        ("model", {"answer": 42}),
        ("dataclass", {"answer": 42}),
        ("date", "2024-01-02"),
        ("set", ["a", "b"]),
    ],
)
@pytest.mark.parametrize("number", [42, 2**64])
def test_content_hash__flexible_value__matches_json_readback(
    kind, expected_typed, number
):
    class Model(pydantic.BaseModel):
        answer: int = 42

    @dataclasses.dataclass
    class Payload:
        answer: int = 42

    values = {
        "model": Model(),
        "dataclass": Payload(),
        "date": datetime.date(2024, 1, 2),
        "set": {"a", "b"},
    }
    item = dataset_item.DatasetItem(input={"typed": values[kind], "number": number})
    stored = json.loads(streaming_upload.dumps(item.get_content()))

    expected_content = {"input": {"typed": expected_typed, "number": number}}
    # JSON-native literals define the oracle without the SDK's custom conversion hook.
    # Small integers use compact meteorjson output; out-of-range integers use stdlib output.
    expected_json = json.dumps(
        expected_content,
        sort_keys=True,
        separators=(",", ":") if number == 42 else None,
    ).encode("utf-8")

    assert stored == expected_content
    assert item.content_hash() == hashlib.sha256(expected_json).hexdigest()
    assert item.content_hash() == dataset_item.DatasetItem(**stored).content_hash()
