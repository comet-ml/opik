import pytest

from opik_optimizer.utils.text import split_sentences


@pytest.mark.parametrize(
    "text,expected",
    [
        ("Use e.g. this tool. Done", ["Use e.g. this tool", "Done"]),
        ("E.g. this (i.e. that). Done.", ["E.g. this (i.e. that)", "Done"]),
        ("Ask Dr. Lee\nor Mr.\nSmith. Done", ["Ask Dr. Lee\nor Mr.\nSmith", "Done"]),
        ("Compare A vs. B. Done", ["Compare A vs. B", "Done"]),
    ],
)
def test_split_sentences__abbreviation__stays_whole(
    text: str, expected: list[str]
) -> None:
    assert split_sentences(text) == expected


@pytest.mark.parametrize(
    "text", ["Be brief. Use tools, e.g.", "Be brief. Use tools, e.g. \n"]
)
def test_split_sentences__abbreviation_ends_the_text__period_dropped(text: str) -> None:
    # Callers put the last period back, so keeping it would double it.
    assert split_sentences(text) == ["Be brief", "Use tools, e.g"]


def test_split_sentences__ellipsis__no_dots_left_behind() -> None:
    assert split_sentences("Wait... then go. Done") == ["Wait", "then go", "Done"]


def test_split_sentences__period_inside_closing_quote__not_split() -> None:
    # Splitting here would separate the quote from its sentence.
    text = 'He said "done." Next step'
    assert split_sentences(text) == [text]


def test_split_sentences__words_that_look_like_abbreviations__split() -> None:
    text = "Wait 50 ms. Draw on canvas. Add names, dates, etc. Done"
    assert split_sentences(text) == [
        "Wait 50 ms",
        "Draw on canvas",
        "Add names, dates, etc",
        "Done",
    ]
