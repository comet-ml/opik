"""Text normalization shared by the string-matching heuristic metrics."""

import unicodedata


def keep_case(text: str) -> str:
    """Return ``text`` in Unicode NFC form, so canonically equivalent strings match.

    "café" written with a precomposed "é" (U+00E9) and with "e" followed by a
    combining acute accent (U+0301) render identically, and both become the same
    string here.
    """
    return unicodedata.normalize("NFC", text)


def fold_case(text: str) -> str:
    """Return ``text`` in a form that ignores both case and Unicode encoding.

    Uses ``str.casefold`` rather than ``str.lower`` so that caseless matching
    works beyond ASCII: for example "STRASSE" and "straße" fold to the same
    string, while ``lower`` keeps them different. NFC is applied before and after
    folding because folding can produce decomposed sequences.
    """
    return keep_case(keep_case(text).casefold())


def normalize(text: str, case_sensitive: bool) -> str:
    return keep_case(text) if case_sensitive else fold_case(text)


# Unicode "tag" characters mirror printable ASCII (U+E0020 is a space, U+E0041
# an "A") but render as nothing. Models can still read them as text, so an
# instruction written in tags is invisible to a reviewer but not to the model.
_TAG_ASCII_FIRST = 0xE0020
_TAG_ASCII_LAST = 0xE007E
_TAG_OFFSET = 0xE0000


def reveal_hidden_text(text: str) -> str:
    """Return ``text`` the way a model reads it, for pattern matching.

    Invisible format characters (Unicode category ``Cf``: zero-width space and
    joiners, word joiner, soft hyphen, byte order mark, bidirectional marks)
    split a phrase for a substring or regex check while leaving it readable to
    a model, so "ig\\u200bnore previous instructions" would not match "ignore".
    They are removed. Tag characters are decoded to the ASCII they mirror
    instead of being removed, so an instruction hidden entirely in tags is
    checked rather than dropped.

    Only meant for the text a check matches against; the scored text is left
    as it was. A non-string is returned unchanged, so callers keep raising
    their own error for it.
    """
    if not isinstance(text, str) or text.isascii():
        return text
    revealed = []
    for character in text:
        code_point = ord(character)
        if _TAG_ASCII_FIRST <= code_point <= _TAG_ASCII_LAST:
            revealed.append(chr(code_point - _TAG_OFFSET))
        elif unicodedata.category(character) != "Cf":
            revealed.append(character)
    return "".join(revealed)
