import json
import re
from functools import cache
from importlib.resources import files
from typing import Any

_DATA = files("opik_genui") / "data"


def _read_text(name: str) -> str:
    return (_DATA / name).read_text(encoding="utf-8")


@cache
def _engine() -> dict[str, Any]:
    return json.loads(_read_text("engine.json"))


__version__: str = _engine()["version"]
ENGINE_VERSION: int = _engine()["engine_version"]
AREAS: tuple[str, ...] = tuple(_engine()["areas"])
LIBRARIES: tuple[str, ...] = tuple(_engine()["libraries"])
MAX_HTML_LENGTH: int = _engine()["max_html_length"]
MAX_VIEW_STATE_LENGTH: int = _engine()["max_view_state_length"]
MAX_VIEW_STATE_KEYS: int = _engine()["max_view_state_keys"]
VIEW_STATE_MIN_INTERVAL_MS: int = _engine()["view_state_min_interval_ms"]
SUMMARY_MAX_LENGTH: int = _engine()["summary_max_length"]
OUTPUT_SCHEMA: dict[str, Any] = _engine()["output_schema"]
TOKENS: dict[str, dict[str, str]] = _engine()["tokens"]
OUTPUT_SHAPE: str = _read_text("output-shape.txt").removesuffix("\n")
QUERY_CONTRACT: str = _read_text("query-contract.txt").removesuffix("\n")
CLICKHOUSE_SCHEMA_CORE: str = _read_text("schema-clickhouse-core.txt").removesuffix(
    "\n"
)
CLICKHOUSE_SCHEMA_EXTENDED: str = _read_text(
    "schema-clickhouse-extended.txt"
).removesuffix("\n")
CLICKHOUSE_SCHEMA: str = f"{CLICKHOUSE_SCHEMA_CORE}\n\n{CLICKHOUSE_SCHEMA_EXTENDED}"


def prompt(area: str) -> str:
    if area not in AREAS:
        raise ValueError(f'unknown area "{area}"; expected one of {", ".join(AREAS)}')
    return _read_text(f"prompt-{area}.txt").removesuffix("\n")


def repair_prompt(html: str, error: str) -> str:
    values = {"html": html, "error": error}
    template = _read_text("repair.txt").removesuffix("\n")
    return re.sub(
        r"\{\{(html|error)\}\}", lambda match: values[match.group(1)], template
    )


__all__ = [
    "AREAS",
    "CLICKHOUSE_SCHEMA",
    "CLICKHOUSE_SCHEMA_CORE",
    "CLICKHOUSE_SCHEMA_EXTENDED",
    "ENGINE_VERSION",
    "LIBRARIES",
    "MAX_HTML_LENGTH",
    "MAX_VIEW_STATE_KEYS",
    "MAX_VIEW_STATE_LENGTH",
    "OUTPUT_SCHEMA",
    "OUTPUT_SHAPE",
    "QUERY_CONTRACT",
    "SUMMARY_MAX_LENGTH",
    "TOKENS",
    "VIEW_STATE_MIN_INTERVAL_MS",
    "__version__",
    "prompt",
    "repair_prompt",
]
