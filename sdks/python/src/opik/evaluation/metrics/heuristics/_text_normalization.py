"""Text normalization shared by the string-matching heuristic metrics."""

import bisect
import unicodedata
from typing import List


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

# Unicode's Default_Ignorable_Code_Point property (DerivedCoreProperties.txt):
# characters a renderer shows as nothing. Besides format characters it covers
# variation selectors, Hangul fillers and the combining grapheme joiner, which
# are not category Cf. Inclusive ranges, sorted by start.
_DEFAULT_IGNORABLE_RANGES = (
    (0x00AD, 0x00AD),  # soft hyphen
    (0x034F, 0x034F),  # combining grapheme joiner
    (0x061C, 0x061C),  # Arabic letter mark
    (0x115F, 0x1160),  # Hangul choseong and jungseong fillers
    (0x17B4, 0x17B5),  # Khmer inherent vowels
    (0x180B, 0x180F),  # Mongolian free variation selectors, vowel separator
    (0x200B, 0x200F),  # zero-width space, joiners, directional marks
    (0x202A, 0x202E),  # directional embeddings and overrides
    (0x2060, 0x206F),  # word joiner, invisible operators, isolates
    (0x3164, 0x3164),  # Hangul filler
    (0xFE00, 0xFE0F),  # variation selectors 1-16
    (0xFEFF, 0xFEFF),  # zero-width no-break space (byte order mark)
    (0xFFA0, 0xFFA0),  # halfwidth Hangul filler
    (0xFFF0, 0xFFF8),  # reserved
    (0x1BCA0, 0x1BCA3),  # shorthand format controls
    (0x1D173, 0x1D17A),  # musical symbol format controls
    (0xE0000, 0xE0FFF),  # tags, variation selectors 17-256, reserved
)
_DEFAULT_IGNORABLE_STARTS = tuple(first for first, _ in _DEFAULT_IGNORABLE_RANGES)


def _is_invisible(character: str) -> bool:
    code_point = ord(character)
    index = bisect.bisect_right(_DEFAULT_IGNORABLE_STARTS, code_point) - 1
    if index >= 0 and code_point <= _DEFAULT_IGNORABLE_RANGES[index][1]:
        return True
    return unicodedata.category(character) == "Cf"


def reveal_hidden_text(text: str, separator: str = "") -> str:
    """Return ``text`` the way a model reads it, for pattern matching.

    Invisible characters split a phrase for a substring or regex check while
    leaving it readable to a model, so "ig\\u200bnore previous instructions"
    would not match "ignore". Every default-ignorable code point (zero-width
    space and joiners, soft hyphen, byte order mark, directional marks,
    variation selectors, Hangul fillers, ...) and every other format character
    (category ``Cf``) is removed. Tag characters are decoded to the ASCII they
    mirror instead, so an instruction hidden entirely in tags is checked
    rather than dropped.

    With a ``separator``, each run of invisible characters between two
    non-whitespace characters is replaced by one ``separator`` instead of being
    removed. This covers an invisible character standing in for a space
    ("ignore\\u200bprevious instructions"), which removal glues into one word.
    A phrase that mixes both tricks (one invisible character inside a word and
    another in place of a space) is caught by neither version.

    Only meant for the text a check matches against; the scored text is left
    as it was. A non-string is returned unchanged, so callers keep raising
    their own error for it.
    """
    if not isinstance(text, str) or text.isascii():
        return text
    revealed: List[str] = []
    after_invisible = False
    for character in text:
        code_point = ord(character)
        if _TAG_ASCII_FIRST <= code_point <= _TAG_ASCII_LAST:
            visible = chr(code_point - _TAG_OFFSET)
        elif _is_invisible(character):
            after_invisible = True
            continue
        else:
            visible = character
        # A run of invisible characters becomes one separator, and none next to
        # whitespace, so "you\u200b\u200bidiot" and "you \u200bidiot" both read
        # "you idiot".
        if (
            after_invisible
            and revealed
            and not visible.isspace()
            and not revealed[-1].isspace()
        ):
            revealed.append(separator)
        after_invisible = False
        revealed.append(visible)
    return "".join(revealed)
