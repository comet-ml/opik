from opik.api_key.opik_api_key import DELIMITER_CHAR, parse_api_key
from opik.logging_messages import (
    PARSE_OPIK_KEY_EMPTY_EXPECTED_ATTRIBUTES,
    PARSE_OPIK_KEY_MALFORMED_ATTRIBUTES,
    PARSE_OPIK_KEY_TOO_MANY_PARTS,
)

import pytest

from ...testlib import fake_api_key


@pytest.mark.parametrize("raw_key", ["", None])
def test_parse_api_key__empty_key(raw_key, capture_log):
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is None


def test_parse_api_key__one_part():
    raw_key = "some API key"
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is not None
    assert comet_api_key.api_key == raw_key
    assert comet_api_key.short_api_key == raw_key


def test_parse_api_key__no_expected_attributes(capture_log):
    raw_key = "some API key"
    comet_api_key = parse_api_key(raw_key + DELIMITER_CHAR)

    assert comet_api_key is not None
    assert comet_api_key.api_key == raw_key
    assert comet_api_key.short_api_key == raw_key

    assert PARSE_OPIK_KEY_EMPTY_EXPECTED_ATTRIBUTES in capture_log.messages
    assert "some API key" not in " ".join(capture_log.messages)


def test_parse_api_key__too_many_parts(capture_log):
    raw_key = "some API key" + DELIMITER_CHAR + "one" + DELIMITER_CHAR + "two"
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is None
    assert PARSE_OPIK_KEY_TOO_MANY_PARTS % 3 in capture_log.messages
    assert "some API key" not in " ".join(capture_log.messages)


def test_parse_api_key__happy_path__with_padding():
    # attributes: {"baseUrl": "https://www.comet.com"}
    raw_key = (
        fake_api_key.SHORT_API_KEY
        + DELIMITER_CHAR
        + "eyJiYXNlVXJsIjoiaHR0cHM6Ly93d3cuY29tZXQuY29tIn0="
    )
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is not None
    assert comet_api_key.api_key == raw_key
    assert comet_api_key.short_api_key == fake_api_key.SHORT_API_KEY

    assert comet_api_key.base_url == "https://www.comet.com"
    assert comet_api_key["baseUrl"] == "https://www.comet.com"


def test_parse_api_key__happy_path__no_padding():
    # attributes: {"baseUrl": "https://www.comet.com"}
    raw_key = (
        fake_api_key.SHORT_API_KEY
        + DELIMITER_CHAR
        + "eyJiYXNlVXJsIjoiaHR0cHM6Ly93d3cuY29tZXQuY29tIn0"
    )
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is not None
    assert comet_api_key.api_key == raw_key
    assert comet_api_key.short_api_key == fake_api_key.SHORT_API_KEY

    assert comet_api_key.base_url == "https://www.comet.com"
    assert comet_api_key["baseUrl"] == "https://www.comet.com"


@pytest.mark.parametrize(
    "raw_key",
    [
        fake_api_key.SHORT_API_KEY
        + DELIMITER_CHAR
        + "eyJiYXNlVXJsIjoiaHR0cHM6Ly93d3cuY29tZXQuY29tIn0===",
        fake_api_key.SHORT_API_KEY
        + DELIMITER_CHAR
        + "eyJiYXNlVXJsIjoiaHR0cHM6Ly93d3cuY29tZXQuY29tIn0==",
    ],
)
def test_parse_api_key__happy_path__wrong_padding(raw_key):
    # attributes: {"baseUrl": "https://www.comet.com"}
    comet_api_key = parse_api_key(raw_key)

    assert comet_api_key is not None
    assert comet_api_key.api_key == raw_key
    assert comet_api_key.short_api_key == fake_api_key.SHORT_API_KEY

    assert comet_api_key.base_url == "https://www.comet.com"
    assert comet_api_key["baseUrl"] == "https://www.comet.com"


@pytest.mark.parametrize(
    "attr_string",
    [
        "!!!not-base64!!!",
        # base64 of "hello" -- decodes, but is not JSON
        "aGVsbG8=",
        # base64 of '["x"]' -- JSON, but not an attribute dict
        "WyJ4Il0=",
        # base64 of '"x"' -- JSON, but not an attribute dict
        "Ingi",
        # valid segment with its tail cut off (truncated copy)
        "eyJiYXNlVXJsIjogImh0dHBzOi8vb3Bpay5leGFtcGxlLmNv",
        # valid base64, but not valid UTF-8 (UnicodeDecodeError path)
        "//79",
    ],
)
def test_parse_api_key__malformed_attributes(attr_string, capture_log):
    raw_key = fake_api_key.SHORT_API_KEY + DELIMITER_CHAR + attr_string
    parsed = parse_api_key(raw_key)

    assert parsed is None
    assert PARSE_OPIK_KEY_MALFORMED_ATTRIBUTES in capture_log.messages
    assert fake_api_key.SHORT_API_KEY not in " ".join(capture_log.messages)
    assert attr_string not in " ".join(capture_log.messages)
