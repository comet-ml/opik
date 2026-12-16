# opik-genui

Authoring data for [Opik](https://github.com/comet-ml/opik) views. A view is HTML, CSS and script written by a model and rendered in a sandboxed iframe by the `opik-genui` npm package. This package gives a Python author the prompt to write a view and the constants to check it against.

```
pip install opik-genui
```

It has no dependencies. The version of this package is the Opik release it shipped with, and it always matches the npm package of the same version.

## Usage

```python
import opik_genui

system_prompt = "\n\n".join(
    [
        opik_genui.prompt("widget"),
        opik_genui.OUTPUT_SHAPE,
        opik_genui.QUERY_CONTRACT,
        opik_genui.CLICKHOUSE_SCHEMA,
    ]
)

view = {
    "type": "html",
    "engine_version": opik_genui.ENGINE_VERSION,
    "html": html,
    "inputs": {"rows": {"kind": "query", "query_id": query_id}},
    "libraries": ["vega"],
}
assert len(html) <= opik_genui.MAX_HTML_LENGTH
```

| Name | What it is |
|---|---|
| `prompt(area)` | The authoring prompt for an area. |
| `AREAS` | The places a view can be shown. |
| `LIBRARIES` | The libraries a view may declare. |
| `ENGINE_VERSION` | The HTML contract version a view written with this prompt targets. |
| `MAX_HTML_LENGTH` | The size cap the Opik backend enforces on save. |
| `MAX_VIEW_STATE_LENGTH`, `MAX_VIEW_STATE_KEYS`, `VIEW_STATE_MIN_INTERVAL_MS` | The limits a host enforces on the UI state a view saves through `opikViewState`: characters of JSON, top-level keys and the shortest interval between two writes. |
| `TOKENS` | The `--ov-` token values for light and dark. |
| `OUTPUT_SHAPE` | What an author returns with a view: the html, a one-line summary, the widget size in grid columns and rows, and the libraries. |
| `OUTPUT_SCHEMA` | The same shape as a JSON Schema, for a tool or structured output. |
| `SUMMARY_MAX_LENGTH` | The longest summary an author may return. |
| `repair_prompt(html, error)` | The prompt to fix a view that failed to render, given its html and the error. |
| `QUERY_CONTRACT` | The rules for the saved ClickHouse query behind a widget input: result shape, window placeholders, previous period, row limit, names and scope. |
| `CLICKHOUSE_SCHEMA` | The tables and columns a widget query may read. |
| `CLICKHOUSE_SCHEMA_CORE` | The part of it every workspace can read: the traces, spans and authored_feedback_scores tables, with the scoping, join, query, dialect and performance rules. |
| `CLICKHOUSE_SCHEMA_EXTENDED` | The six other tables, readable where custom charts are on, with the dataset recipes and their performance rules. It follows the core part. |
| `__version__` | The package version. |

## Licence

Apache-2.0.
