import { readdirSync, readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { runInNewContext } from "node:vm";
import { createElement } from "react";
import { renderToString } from "react-dom/server";
import {
  CONTRACTS,
  ENGINE_VERSION,
  VIEW_CSP,
  buildViewDocument,
} from "../src/contract";
import { OUTPUT_SCHEMA, OUTPUT_SHAPE } from "../src/authoring";
import { WIDGET_GRID, prompt } from "../src/guidance";
import { QUERY_CONTRACT } from "../src/queries";
import { HtmlFrame } from "../src/HtmlFrame";
import { TOKENS, TOKEN_NAMES } from "../src/tokens";
import { ViewHost, unsupportedReason } from "../src/ViewHost";
import {
  AREAS,
  LIBRARIES,
  MAX_FRAME_HEIGHT,
  MAX_HTML_LENGTH,
  MAX_VIEW_STATE_KEYS,
  MAX_VIEW_STATE_LENGTH,
  sanitizeViewState,
  type Library,
  type View,
  type ViewStateApi,
} from "../src/view";

const srcDir = fileURLToPath(new URL("../src", import.meta.url));

const sourceFiles = (dir: string): string[] =>
  readdirSync(dir, { withFileTypes: true }).flatMap((entry) =>
    entry.isDirectory()
      ? sourceFiles(resolve(dir, entry.name))
      : /\.(ts|tsx)$/.test(entry.name)
        ? [resolve(dir, entry.name)]
        : [],
  );

const outsideImports = sourceFiles(srcDir).flatMap((file) =>
  [...readFileSync(file, "utf8").matchAll(/from "([^"]+)"/g)]
    .map((m) => m[1])
    .filter(
      (spec) =>
        spec.startsWith("@/") ||
        (spec.startsWith(".") &&
          !resolve(dirname(file), spec).startsWith(srcDir)),
    )
    .map((spec) => `${file.slice(srcDir.length)} -> ${spec}`),
);

const view: View = {
  type: "html",
  engine_version: ENGINE_VERSION,
  html: "<p>Hi</p>",
  inputs: { cost: { kind: "query", query_id: "q-cost" } },
};
const html = (props: Partial<Parameters<typeof HtmlFrame>[0]>) =>
  renderToString(
    createElement(HtmlFrame, {
      html: "<p>Hi</p>",
      engineVersion: ENGINE_VERSION,
      data: {},
      theme: "light",
      ...props,
    }),
  );
const host = (theme: "light" | "dark") =>
  renderToString(
    createElement(ViewHost, {
      view,
      adapter: { fetchInput: () => Promise.resolve([]), theme },
    }),
  );

const document = buildViewDocument(ENGINE_VERSION, "<p>Hi</p>") ?? "";
const withLibrary =
  buildViewDocument(ENGINE_VERSION, "<p>Hi</p>", ["var lib = '</script>';"]) ??
  "";
const frame = html({});
const decoded = (s: string) =>
  s
    .replace(/&#x27;/g, "'")
    .replace(/&quot;/g, '"')
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&");
const prompts = AREAS.map(prompt);

const emptyDocument = buildViewDocument(1, "") ?? "";
const bootstrapStart = emptyDocument.indexOf("<script>") + "<script>".length;
const bootstrapV1 = emptyDocument.slice(
  bootstrapStart,
  emptyDocument.indexOf("</script>", bootstrapStart),
);

const runBootstrap = () => {
  const posted: { method?: string; id?: unknown; params?: unknown }[] = [];
  const listeners: ((e: { source: unknown; data: unknown }) => void)[] = [];
  const timers: (() => void)[] = [];
  const parent = {
    postMessage: (msg: { method?: string }) => posted.push(msg),
  };
  const context: Record<string, unknown> = {
    parent,
    addEventListener: (type: string, fn: (typeof listeners)[number]) => {
      if (type === "message") listeners.push(fn);
    },
    setTimeout: (fn: () => void) => timers.push(fn),
    clearTimeout: () => {},
    ResizeObserver: class {
      observe() {}
    },
    document: {
      documentElement: { style: { setProperty() {} }, setAttribute() {} },
      body: { getBoundingClientRect: () => ({ width: 0, height: 0 }) },
    },
  };
  context.window = context;
  runInNewContext(bootstrapV1, context);
  const deliver = (data: unknown) =>
    listeners.forEach((fn) => fn({ source: parent, data }));
  const state = context.opikViewState as ViewStateApi;
  let dataCalls = 0;
  let stateCalls = 0;
  (context.onViewData as (fn: () => void) => void)(() => dataCalls++);
  state.subscribe(() => stateCalls++);
  deliver({ jsonrpc: "2.0", id: posted[0]?.id, result: {} });
  const initialized = posted.length === 2;
  const emptyBefore = state.get("a") === undefined;
  state.set("b", 2);
  timers[timers.length - 1]?.();
  const isStateChange = (msg: { method?: string }) =>
    msg.method === "opik/notifications/view-state-changed";
  const heldUntilRestored = !posted.some(isStateChange);
  const savedState = (value: unknown) => ({
    jsonrpc: "2.0",
    method: "opik/notifications/view-state",
    params: { state: value },
  });
  deliver(savedState({ a: 1, b: 1 }));
  deliver(savedState({ a: 9 }));
  const sentChanges = posted.filter(isStateChange);
  const sent = sentChanges[0];
  const sentOnce = sentChanges.length === 1;
  const before = posted.length;
  deliver({ jsonrpc: "2.0", method: "opik/unknown", params: {} });
  const ignored = posted.length === before && dataCalls === 0;
  const loop: Record<string, unknown> = {};
  loop.self = loop;
  state.set("constructor", loop);
  state.set("c", 3);
  timers[timers.length - 1]?.();
  const afterLoop = posted.slice(before);
  const loopSaved = afterLoop.find(
    (msg) => msg.method === "opik/notifications/view-state-changed",
  );
  const loopLogged = afterLoop.some(
    (msg) =>
      msg.method === "notifications/message" &&
      JSON.stringify(msg.params).includes("constructor"),
  );
  const beforeMany = posted.length;
  for (let i = 0; i < 40; i++) state.set(`k${i}`, i);
  state.set("k0", 0);
  timers[timers.length - 1]?.();
  const afterMany = posted.slice(beforeMany);
  const manySaved = afterMany.find(
    (msg) => msg.method === "opik/notifications/view-state-changed",
  )?.params as { state?: Record<string, unknown> } | undefined;
  const manyKeys = Object.keys(manySaved?.state ?? {});
  return {
    keepsNewestKeys:
      manyKeys.length === 32 &&
      manyKeys.includes("k39") &&
      manyKeys.includes("k0") &&
      !manyKeys.includes("k8") &&
      !manyKeys.includes("a") &&
      afterMany.some(
        (msg) =>
          msg.method === "notifications/message" &&
          JSON.stringify(msg.params).includes("at most 32 keys"),
      ),
    skipsUnsaveable:
      loopLogged &&
      JSON.stringify(loopSaved?.params) === '{"state":{"a":1,"b":2,"c":3}}' &&
      state.get("constructor") === loop,
    initialized,
    ignored,
    restored:
      emptyBefore &&
      state.get("a") === 1 &&
      state.get("b") === 2 &&
      stateCalls === 1,
    saved:
      heldUntilRestored &&
      sentOnce &&
      sent?.method === "opik/notifications/view-state-changed" &&
      JSON.stringify(sent.params) === '{"state":{"a":1,"b":2}}',
  };
};
const bootstrapRun = runBootstrap();

const cycle: Record<string, unknown> = {};
cycle.self = cycle;

const checks: [string, boolean][] = [
  ["no imports from outside the package", outsideImports.length === 0],
  ["engine version is the latest contract", ENGINE_VERSION === 1],
  [
    "a fill document differs from the default only by the data-ov-fill root attribute",
    buildViewDocument(1, "", [], { fill: true }) ===
      emptyDocument.replace("<html>", "<html data-ov-fill>") &&
      buildViewDocument(1, "", [], { fill: false }) ===
        buildViewDocument(1, ""),
  ],
  [
    "the bootstrap ignores unknown notifications",
    bootstrapRun.initialized && bootstrapRun.ignored,
  ],
  [
    "the bootstrap restores the saved state once, keeping what the view already set",
    bootstrapRun.restored,
  ],
  [
    "the bootstrap sends a state change to the host once the saved state has arrived",
    bootstrapRun.saved,
  ],
  [
    "the bootstrap leaves out a state value that is not JSON, logs it and still saves the rest",
    bootstrapRun.skipsUnsaveable,
  ],
  [
    "the bootstrap saves the newest keys when the state passes the key limit and logs the rest",
    bootstrapRun.keepsNewestKeys,
  ],
  [
    "prompt describes view state",
    prompts.every((p) => p.includes("opikViewState.set(key, value)")),
  ],
  [
    "contracts are numbered from 1 without gaps",
    [...CONTRACTS.keys()].every((v, i) => v === i + 1),
  ],
  ["unknown engine version has no document", !buildViewDocument(0, "x")],
  [
    "inherited object keys are not engine versions",
    ["constructor", "__proto__", "toString", "1"].every(
      (v) => !buildViewDocument(v as unknown as number, "x"),
    ),
  ],
  [
    "view CSP allows no network",
    VIEW_CSP.startsWith("default-src 'none';") &&
      !/connect-src|font-src|frame-src|https?:/.test(VIEW_CSP),
  ],
  ["view CSP allows no eval", !VIEW_CSP.includes("unsafe-eval")],
  [
    "view CSP limits images to data and blob",
    VIEW_CSP.includes("img-src data: blob:"),
  ],
  [
    "view document carries the CSP before any script",
    document.indexOf(VIEW_CSP) > 0 &&
      document.indexOf(VIEW_CSP) < document.indexOf("<script>"),
  ],
  [
    "view document ends with the html in the body",
    document.endsWith("<body><p>Hi</p></body></html>"),
  ],
  [
    "bootstrap closes no script tag early",
    (document.match(/<\/script>/g) ?? []).length === 1,
  ],
  [
    "libraries are inlined after the bootstrap and before the html",
    withLibrary.indexOf("window.onViewData") < withLibrary.indexOf("var lib") &&
      withLibrary.indexOf("var lib") < withLibrary.indexOf("<body>"),
  ],
  [
    "a library closes no script tag early",
    (withLibrary.match(/<\/script>/g) ?? []).length === 2,
  ],
  ["bootstrap exposes onViewData", document.includes("window.onViewData")],
  ["bootstrap exposes onViewTheme", document.includes("window.onViewTheme")],
  [
    "bootstrap checks the message source",
    document.includes("e.source !== __parent"),
  ],
  [
    "bootstrap sizes from the body",
    document.includes("document.body.getBoundingClientRect()"),
  ],
  [
    "bootstrap reports script errors",
    document.includes("notifications/message"),
  ],
  [
    "base styles use the tokens",
    document.includes("var(--ov-type-body-small") &&
      document.includes("var(--ov-text-primary)"),
  ],
  [
    "frame is sandboxed to scripts only",
    frame.includes('sandbox="allow-scripts"'),
  ],
  ["frame starts at the initial height", frame.includes("height:120px")],
  [
    "frame renders the view document",
    decoded(frame).includes(VIEW_CSP) && decoded(frame).includes("<p>Hi</p>"),
  ],
  [
    "unknown engine version renders an error naming it",
    html({ engineVersion: 9 }).includes(
      "written for HTML contract version 9, which this host does not know",
    ),
  ],
  [
    "sanitizeViewState accepts a plain object",
    JSON.stringify(sanitizeViewState({ a: 1, b: { c: [true] } })) ===
      '{"a":1,"b":{"c":[true]}}',
  ],
  [
    "sanitizeViewState rejects arrays, null and strings",
    [[1], null, "x", 1, undefined].every((v) => sanitizeViewState(v) === null),
  ],
  [
    "sanitizeViewState rejects too many keys",
    sanitizeViewState(
      Object.fromEntries(
        Array.from({ length: MAX_VIEW_STATE_KEYS + 1 }, (_, i) => [`k${i}`, i]),
      ),
    ) === null,
  ],
  [
    "sanitizeViewState rejects a long key",
    sanitizeViewState({ ["k".repeat(65)]: 1 }) === null,
  ],
  [
    "sanitizeViewState rejects a too-long state",
    sanitizeViewState({ v: "x".repeat(MAX_VIEW_STATE_LENGTH) }) === null,
  ],
  ["sanitizeViewState rejects a cycle", sanitizeViewState(cycle) === null],
  [
    "light and dark define the same tokens",
    JSON.stringify(Object.keys(TOKENS.dark).sort()) ===
      JSON.stringify([...TOKEN_NAMES].sort()),
  ],
  [
    "every token has a value in both themes",
    Object.values(TOKENS).every((theme) =>
      Object.values(theme).every((value) => typeof value === "string"),
    ),
  ],
  [
    "every token carries the --ov- prefix",
    TOKEN_NAMES.every((name) => name.startsWith("--ov-")),
  ],
  [
    "host wraps the view with the theme and its tokens",
    host("dark").startsWith('<div class="ov-view" data-theme="dark"') &&
      host("dark").includes(
        `--ov-background-primary:${TOKENS.dark["--ov-background-primary"]}`,
      ),
  ],
  [
    "host shows loading before the data",
    host("light").includes("Loading view data"),
  ],
  ["supported view has no reason", unsupportedReason(view) === null],
  [
    "unknown type is refused",
    unsupportedReason({ ...view, type: "markdown" as "html" }) ===
      'The view type "markdown" is not supported.',
  ],
  [
    "unknown engine version is refused",
    unsupportedReason({ ...view, engine_version: 2 })?.includes(
      "version 2, which this host does not know",
    ) === true,
  ],
  [
    "unknown input kind is refused",
    unsupportedReason({
      ...view,
      inputs: { item: { kind: "trace" as "query", query_id: "" } },
    }) === 'The input kind "trace" is not supported.',
  ],
  [
    "unknown library is refused",
    unsupportedReason({ ...view, libraries: ["d3" as Library] }) ===
      'The library "d3" is not supported.',
  ],
  [
    "prompt keeps search, the page-size menu and a page size opt-in",
    prompts.every(
      (p) =>
        p.includes("only when the user asks to search or filter") &&
        p.includes("set pageSize only when the user asks") &&
        !p.includes("rows-per-page menu.") &&
        !p.includes("pageSize defaults to 25"),
    ),
  ],
  [
    "the widget prompt gives a KPI recipe pinned to the old widget",
    [prompt("widget")].every(
      (p) =>
        p.includes("## KPI") &&
        p.includes("font:600 30px/36px var(--ov-font-sans)") &&
        p.includes('" vs previous period"') &&
        p.includes("never show 0 or a −100% change") &&
        p.includes("No data for the selected period") &&
        p.includes("y = 28 − (value − min) / (max − min) × 24") &&
        [
          "12k and 45M",
          "$140 and $4.21k",
          "$0.078",
          "4.7%",
          "2.31 s",
          "0.736",
        ].every((example) => p.includes(example)) &&
        !p.includes("--ov-type-mono-small-strong for stat values,"),
    ),
  ],
  [
    "prompt forbids links and anchors and asks for the URL as plain text",
    prompts.every((p) =>
      p.includes(
        "The view cannot open pages, so never write a link or an anchor. When the user asks for links, show the URL as plain text in a column.",
      ),
    ),
  ],
  [
    "prompt says the table scrolls under a fixed header when its element has a height",
    prompts.every(
      (p) =>
        !p.includes("a sticky header") &&
        p.includes("when the element has a height, the rows scroll inside it"),
    ),
  ],
  [
    "prompt tells a chart to fit its container, axes and legend included",
    prompts.every(
      (p) =>
        p.includes('autosize: { type: "fit", contains: "padding" }') &&
        p.includes('width: "container", height: "container"'),
    ),
  ],
  [
    "prompt names every library",
    prompts.every((p) => LIBRARIES.every((name) => p.includes(`"${name}"`))),
  ],
  [
    "prompt lists every token",
    prompts.every((p) => TOKEN_NAMES.every((name) => p.includes(name))),
  ],
  [
    "prompt describes the data callback",
    prompts.every((p) => p.includes("onViewData(function (data)")),
  ],
  [
    "prompt describes the theme callback",
    prompts.every((p) => p.includes("onViewTheme(function (theme)")),
  ],
  [
    "prompt asks for a fluid layout and states the frame height cap",
    prompts.every(
      (p) =>
        p.includes("## Layout") &&
        p.includes(`${MAX_FRAME_HEIGHT.toLocaleString("en-US")} px`),
    ),
  ],
  [
    "the widget prompt tells a view how to fill the widget",
    prompt("widget").includes("html[data-ov-fill] body height:100%"),
  ],
  [
    "prompt names the attribute of a frame with a fixed height",
    prompts.every((p) => p.includes("the attribute data-ov-fill")),
  ],
  [
    "prompt states the size cap",
    prompts.every((p) =>
      p.includes(`${MAX_HTML_LENGTH.toLocaleString("en-US")} characters`),
    ),
  ],
  [
    "the output shape names every library",
    LIBRARIES.every((name) => OUTPUT_SHAPE.includes(`"${name}"`)),
  ],
  [
    "output schema limits the widget size to the grid and allows every library",
    OUTPUT_SCHEMA.properties.columns.maximum === WIDGET_GRID.columns &&
      OUTPUT_SCHEMA.properties.rows.maximum === WIDGET_GRID.max_rows &&
      OUTPUT_SCHEMA.properties.libraries.items.enum.join() === LIBRARIES.join(),
  ],
  [
    "the widget prompt states the grid",
    prompt("widget").includes(`${WIDGET_GRID.columns} columns wide`) &&
      prompt("widget").includes(`rows, 1 to ${WIDGET_GRID.max_rows}`),
  ],
  [
    "the widget prompt carries no query or schema rules",
    prompts.every(
      (p) => !p.includes("{{window_start}}") && !p.includes("ClickHouse"),
    ),
  ],
  [
    "query contract names both window placeholders",
    QUERY_CONTRACT.includes("{{window_start}}") &&
      QUERY_CONTRACT.includes("{{window_end}}"),
  ],
];

let failed = 0;
for (const [name, ok] of checks) {
  console.log(`${ok ? "ok  " : "FAIL"} ${name}`);
  if (!ok) failed++;
}
for (const line of outsideImports) console.log(`     ${line}`);
console.log(`${checks.length - failed}/${checks.length} checks passed`);
process.exit(failed ? 1 : 0);
