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
});

describe("withTables", () => {
  it("replaces only the table and keeps the texts around it", () => {
    const { config, found } = withTables(
      dashboard(
        "d",
        text("Other", "| Keep |\n| --- |"),
        text(PARTS, "Before\n\n| Old |\n| --- |\n| 1 |\n\nAfter | this"),
      ).config,
      { [PARTS]: "| New $& |" },
    );
    expect(config.sections[0].widgets).toEqual([
      text("Other", "| Keep |\n| --- |"),
      text(PARTS, "Before\n\n| New $& |\n\nAfter | this"),
    ]);
    expect([...found]).toEqual([PARTS]);
  });

  it("leaves a widget alone when its table was removed, or it is a chart", () => {
    const { config } = dashboard(
      "d",
      text(PARTS, "No table here"),
      { id: "c", type: "project_metrics", title: FOLDERS, config: {} },
      { id: "e", type: "project_metrics", title: FOLDERS },
    );
    const result = withTables(config, tablesOf(report, report));
    expect(result.config).toEqual(config);
    expect(result.found.size).toBe(0);
  });
});

describe("refreshTables", () => {
  const callWith = (dashboards: object[]) =>
    vi.fn(async (_: string, request: { method: string; body?: string }) =>
      request.method === "GET" ? { content: dashboards } : {},
    );

  it("saves only the dashboards that have one of the tables", async () => {
    const call = callWith([
      dashboard("charts", text("Other", "| a |")),
      dashboard("overview", text(CHANGES, "| a |")),
      dashboard("product", text(PARTS, "| a |")),
      dashboard("developers", text(FOLDERS, "| a |")),
    ]);

    await refreshTables(report, report, "project-id", call);

    expect(call.mock.calls.map(([route, r]) => `${r.method} ${route}`)).toEqual(
      [
        "GET /v1/private/insights-views?project_id=project-id&size=100",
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

  it("says which table it could not find", async () => {
    await expect(
      refreshTables(
        report,
        report,
        "project-id",
        callWith([
          dashboard("both", text(PARTS, "| a |"), text(CHANGES, "| a |")),
        ]),
      ),
    ).rejects.toThrow(
      'no dashboard has a table called "Folders with the most"',
    );
  });
});
