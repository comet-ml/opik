import { describe, expect, it, vi } from "vitest";
import { buildReport } from "./oort-report.mjs";
import { refreshTables, tablesOf, withTables } from "./drift-tables.mjs";

const found = (file: string, check: string) => ({
  file,
  line: 1,
  column: 1,
  check,
  message: "",
  source: "",
});
const LOGS = "src/v2/pages-shared/traces/A.tsx";
const DATASETS = "src/v2/pages/DatasetsPage/A.tsx";

const report = buildReport({
  sha: "c44610e38f",
  date: "2027-01-04",
  problems: [
    ...Array(1200).fill(found(LOGS, "light-slate-text")),
    found(LOGS, "wrong-term"),
    found(DATASETS, "vague-error"),
    ...Array(3).fill(found(DATASETS, "arbitrary-value")),
    found("src/api/datasets/useA.ts", "vague-error"),
    found("src/api/traces/useB.ts", "vague-error"),
    found("src/lib/a.ts", "raw-element"),
    found("src/lib/a.ts", "duplicate-component"),
  ],
  lineCounts: { [LOGS]: 1000 },
});
const CHANGES = "What changed";
const PARTS = "Where most of them are";
const FOLDERS = "Folders with the most";

const dashboard = (id: string, ...widgets: object[]) => ({
  id,
  config: { version: 5, sections: [{ id: "s", widgets }], lastModified: 1 },
});
const text = (title: string, content: string) => ({
  id: title,
  type: "text_markdown",
  title,
  config: { content },
});

describe("tablesOf", () => {
  it("ranks the parts by what users notice, without the shared code", () => {
    expect(tablesOf(report, report)[PARTS]).toBe(
      [
        "| Part of Opik | Places on 4 Jan 2027 |",
        "| --- | ---: |",
        "| Logs and traces | 1,202 |",
        "| Datasets | 2 |",
      ].join("\n"),
    );
  });

  it("ranks the folders by every kind, with the API hooks as one folder", () => {
    expect(tablesOf(report, report)[FOLDERS]).toBe(
      [
        "| Folder | Places on 4 Jan 2027 |",
        "| --- | ---: |",
        "| `src/v2/pages-shared/traces` | 1,201 |",
        "| `src/v2/pages/DatasetsPage` | 4 |",
        "| `src/api` | 2 |",
        "| `src/lib` | 1 |",
      ].join("\n"),
    );
  });

  it("doesn't let a folder name end the code or the table cell", () => {
    const top_folders = [["src/`![x](https://a.b)`|c\\|d", 1]];
    expect(tablesOf({ ...report, top_folders }, report)[FOLDERS]).toContain(
      "\n| `src/_![x](https://a.b)__c__d` | 1 |",
    );
  });
});

describe("withTables", () => {
  it("replaces only our table and keeps everything around it", () => {
    const { config, found } = withTables(
      dashboard(
        "d",
        text("Other", "| Part | On 4 Jan 2027 |\n| --- |"),
        text(
          PARTS,
          "| Part | Owner |\n| --- |\n\nBefore\n\n| Part | On 28 Dec 2026 |\n| --- |\n| 1 |\n\nAfter | this",
        ),
      ).config,
      { [PARTS]: "| Part | On 4 Jan 2027 |\n| $& |" },
    );
    expect(config.sections[0].widgets).toEqual([
      text("Other", "| Part | On 4 Jan 2027 |\n| --- |"),
      text(
        PARTS,
        "| Part | Owner |\n| --- |\n\nBefore\n\n| Part | On 4 Jan 2027 |\n| $& |\n\nAfter | this",
      ),
    ]);
    expect([...found]).toEqual([PARTS]);
  });

  it("finds its own tables again with the next report", () => {
    const tables = tablesOf(report, { ...report, date: "2026-12-28" });
    const next = tablesOf({ ...report, date: "2027-01-11" }, report);
    const { config } = dashboard(
      "d",
      ...Object.entries(tables).map(([title, table]) => text(title, table)),
    );
    const result = withTables(config, next);
    expect(result.config.sections[0].widgets).toEqual(
      Object.entries(next).map(([title, table]) => text(title, table)),
    );
    expect([...result.found]).toEqual(Object.keys(tables));
  });

  it("leaves a widget alone when our table was removed, or it is a chart", () => {
    const { config } = dashboard(
      "d",
      text(PARTS, "No table here"),
      text(FOLDERS, "| Folder | Owner |\n| --- |"),
      { id: "c", type: "project_metrics", title: FOLDERS, config: {} },
      { id: "e", type: "project_metrics", title: FOLDERS },
    );
    const result = withTables(config, tablesOf(report, report));
    expect(result.config).toEqual(config);
    expect(result.found.size).toBe(0);
  });
});

describe("refreshTables", () => {
  const OLD_PARTS = "| Part of Opik | Places on 28 Dec 2026 |";
  const OLD_CHANGES = "| Since 21 Dec 2026 | Change | Mostly in |";
  const OLD_FOLDERS = "| Folder | Places on 28 Dec 2026 |";
  const callWith = (dashboards: object[]) =>
    vi.fn(async (route: string, request: { method: string; body?: string }) => {
      if (request.method !== "GET") return {};
      const query = new URLSearchParams(route.split("?")[1]);
      const [page, size] = [query.get("page"), query.get("size")].map(Number);
      return {
        content: dashboards.slice((page - 1) * size, page * size),
      };
    });

  it("saves only the dashboards that have one of the tables", async () => {
    const call = callWith([
      dashboard("charts", text("Other", "| a |")),
      dashboard("overview", text(CHANGES, OLD_CHANGES)),
      dashboard("product", text(PARTS, OLD_PARTS)),
      dashboard("developers", text(FOLDERS, OLD_FOLDERS)),
    ]);

    await refreshTables(report, report, "project-id", call);

    expect(call.mock.calls.map(([route, r]) => `${r.method} ${route}`)).toEqual(
      [
        "GET /v1/private/insights-views?project_id=project-id&page=1&size=100",
        "PATCH /v1/private/insights-views/overview",
        "PATCH /v1/private/insights-views/product",
        "PATCH /v1/private/insights-views/developers",
      ],
    );
    const { config } = JSON.parse(call.mock.calls[2][1].body!);
    expect(config.sections[0].widgets[0].config.content).toBe(
      tablesOf(report, report)[PARTS],
    );
    expect(config.version).toBe(5);
    expect(config.lastModified).toBeGreaterThan(1);
  });

  it("also finds a table on the 101st dashboard", async () => {
    const call = callWith([
      dashboard("overview", text(CHANGES, OLD_CHANGES)),
      dashboard("product", text(PARTS, OLD_PARTS)),
      ...Array.from({ length: 98 }, (_, i) => dashboard(`other-${i}`)),
      dashboard("developers", text(FOLDERS, OLD_FOLDERS)),
    ]);

    await refreshTables(report, report, "project-id", call);

    expect(call.mock.calls.map(([route]) => route)).toContain(
      "/v1/private/insights-views/developers",
    );
  });

  it("says which table it could not find", async () => {
    await expect(
      refreshTables(
        report,
        report,
        "project-id",
        callWith([
          dashboard("both", text(PARTS, OLD_PARTS), text(CHANGES, OLD_CHANGES)),
        ]),
      ),
    ).rejects.toThrow(
      'no dashboard has a table called "Folders with the most"',
    );
  });
});
