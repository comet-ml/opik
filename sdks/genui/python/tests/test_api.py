import json
import re
from pathlib import Path

import pytest

import opik_genui

DATA = Path(__file__).parent.parent / "src" / "opik_genui" / "data"


def test_constants__match_engine_json():
    engine = json.loads((DATA / "engine.json").read_text())
    assert opik_genui.__version__ == engine["version"]
    assert opik_genui.ENGINE_VERSION == engine["engine_version"]
    assert isinstance(opik_genui.ENGINE_VERSION, int)
    assert opik_genui.AREAS == ("widget",)
    assert opik_genui.LIBRARIES == ("vega", "table")
    assert opik_genui.MAX_HTML_LENGTH == engine["max_html_length"]
    assert opik_genui.MAX_VIEW_STATE_LENGTH == engine["max_view_state_length"] == 8192
    assert opik_genui.MAX_VIEW_STATE_KEYS == engine["max_view_state_keys"] == 32
    assert (
        opik_genui.VIEW_STATE_MIN_INTERVAL_MS
        == engine["view_state_min_interval_ms"]
        == 500
    )
    assert opik_genui.TOKENS == engine["tokens"]
    assert opik_genui.OUTPUT_SCHEMA == engine["output_schema"]
    assert opik_genui.SUMMARY_MAX_LENGTH == engine["summary_max_length"]


def test_tokens__light_and_dark_define_the_same_names():
    assert set(opik_genui.TOKENS["light"]) == set(opik_genui.TOKENS["dark"])


def test_prompt__returns_the_emitted_prompt_per_area():
    for area in opik_genui.AREAS:
        assert opik_genui.prompt(area) == (
            DATA / f"prompt-{area}.txt"
        ).read_text().removesuffix("\n")


def test_prompt__lists_every_token_and_the_size_cap():
    text = opik_genui.prompt("widget")
    missing = [
        name
        for name in opik_genui.TOKENS["light"]
        if not re.search(rf"{re.escape(name)}(?![\w-])", text)
    ]
    assert not missing, missing
    assert f"{opik_genui.MAX_HTML_LENGTH:,} characters" in text


def test_prompt__unknown_area__raises():
    with pytest.raises(ValueError, match='unknown area "dashboard"'):
        opik_genui.prompt("dashboard")


def test_repair_prompt__substitutes_once():
    text = opik_genui.repair_prompt(html="<p>{{error}}</p>", error="boom {{html}}")
    assert "Error:\nboom {{html}}\n\nPrevious html:\n<p>{{error}}</p>" in text
    assert text.startswith("## Repair")


def test_the_schema_reference_is_its_core_part_followed_by_the_extended_one():
    core = opik_genui.CLICKHOUSE_SCHEMA_CORE
    extended = opik_genui.CLICKHOUSE_SCHEMA_EXTENDED

    assert opik_genui.CLICKHOUSE_SCHEMA == f"{core}\n\n{extended}"
    assert "## traces" in core and "## Join keys" in core
    assert "experiments" not in core and "trace_threads" not in core
    assert extended.startswith("## Scoping of these tables")
    assert "## feedback_scores" in extended
