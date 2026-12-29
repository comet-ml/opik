import csv

import pytest

from opik.cli.exports import utils


def _write_and_read_back(tmp_path, value):
    file_path = tmp_path / "trace.csv"
    utils.write_csv_data(
        {"trace": {"id": "t1", "name": value}, "spans": []},
        file_path,
        utils.trace_to_csv_rows,
    )
    with open(file_path, newline="", encoding="utf-8") as csv_file:
        return next(csv.DictReader(csv_file))["trace_name"]


@pytest.mark.parametrize(
    "value",
    [
        "=1+1",
        "+1+1",
        "-1+1",
        "@SUM(1,1)",
        "\t=1+1",
        "\r=1+1",
        "- item",
        "+1 555 0100",
        "'=1+1",
        "''-x",
        " =1+1",
        "\n=1+1",
        "\u3000=1+1",
        "\u200b=1+1",
        "\uff1d1+1",
        "-inf",
    ],
)
def test_write_csv_data__text_read_as_formula__written_with_leading_quote(
    tmp_path, value
):
    assert _write_and_read_back(tmp_path, value) == f"'{value}"


@pytest.mark.parametrize(
    "value",
    [
        "hello",
        "",
        "-0.5",
        "+1",
        "-12",
        "-1.5e-3",
        "-1 ",
        "-1\n",
        "'quoted",
        " hello",
        "a=1",
        "строка",
        "line one\nline two",
        '{"a": "=1"}',
    ],
)
def test_write_csv_data__other_text__written_unchanged(tmp_path, value):
    assert _write_and_read_back(tmp_path, value) == value


def test_write_csv_data__non_string_values__written_unchanged(tmp_path):
    file_path = tmp_path / "trace.csv"
    utils.write_csv_data(
        {
            "trace": {"id": "t1", "score": -1, "ratio": -0.5, "tags": ["=1"]},
            "spans": [],
        },
        file_path,
        utils.trace_to_csv_rows,
    )
    with open(file_path, newline="", encoding="utf-8") as csv_file:
        row = next(csv.DictReader(csv_file))

    assert row["trace_score"] == "-1"
    assert row["trace_ratio"] == "-0.5"
    assert row["trace_tags"] == "['=1']"
