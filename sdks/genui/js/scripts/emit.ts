import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { ENGINE_VERSION } from "../src/contract";
import { OUTPUT_SCHEMA, OUTPUT_SHAPE, REPAIR_TEMPLATE } from "../src/authoring";
import { prompt } from "../src/guidance";
import {
  CLICKHOUSE_SCHEMA_CORE,
  CLICKHOUSE_SCHEMA_EXTENDED,
  QUERY_CONTRACT,
} from "../src/queries";
import { TOKENS } from "../src/tokens";
import {
  AREAS,
  LIBRARIES,
  MAX_HTML_LENGTH,
  MAX_VIEW_STATE_KEYS,
  MAX_VIEW_STATE_LENGTH,
  SUMMARY_MAX_LENGTH,
  VIEW_STATE_MIN_INTERVAL_MS,
} from "../src/view";

const { version } = JSON.parse(
  readFileSync(new URL("../package.json", import.meta.url), "utf8"),
) as { version: string };

const data = new URL("../../python/src/opik_genui/data/", import.meta.url);

const files: Record<string, string> = {
  "engine.json":
    JSON.stringify(
      {
        version,
        engine_version: ENGINE_VERSION,
        areas: AREAS,
        libraries: LIBRARIES,
        max_html_length: MAX_HTML_LENGTH,
        max_view_state_length: MAX_VIEW_STATE_LENGTH,
        max_view_state_keys: MAX_VIEW_STATE_KEYS,
        view_state_min_interval_ms: VIEW_STATE_MIN_INTERVAL_MS,
        summary_max_length: SUMMARY_MAX_LENGTH,
        output_schema: OUTPUT_SCHEMA,
        tokens: TOKENS,
      },
      null,
      2,
    ) + "\n",
  ...Object.fromEntries(
    AREAS.map((area) => [`prompt-${area}.txt`, prompt(area) + "\n"]),
  ),
  "output-shape.txt": OUTPUT_SHAPE + "\n",
  "repair.txt": REPAIR_TEMPLATE + "\n",
  "query-contract.txt": QUERY_CONTRACT + "\n",
  "schema-clickhouse-core.txt": CLICKHOUSE_SCHEMA_CORE + "\n",
  "schema-clickhouse-extended.txt": CLICKHOUSE_SCHEMA_EXTENDED + "\n",
};

rmSync(data, { recursive: true, force: true });
mkdirSync(data, { recursive: true });
for (const [name, content] of Object.entries(files)) {
  writeFileSync(new URL(name, data), content);
  console.log(`wrote python/src/opik_genui/data/${name}`);
}
