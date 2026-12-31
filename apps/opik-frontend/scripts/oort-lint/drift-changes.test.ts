import { describe, expect, it, vi } from "vitest";
import {
  changesTable,
  reportToCompareWith,
  slackMessage,
} from "./drift-changes.mjs";
import { buildReport } from "./oort-report.mjs";

const TOPICS = "src/v2/pages/TopicsPage/A.tsx";
const DATASETS = "src/v2/pages/DatasetsPage/A.tsx";

const reportOf = (date: string, counts: [string, string, number][]) =>
  buildReport({
    sha: "c44610e38f",
    date,
    problems: counts.flatMap(([file, check, n]) =>
      Array(n).fill({
        file,
        line: 1,
        column: 1,
        check,
        message: "",
        source: "",
      }),
    ),
    lineCounts: { [TOPICS]: 1000 },
  });

const before = reportOf("2026-12-28", [
  [TOPICS, "light-slate-text", 1005],
  [DATASETS, "light-slate-text", 10],
  [TOPICS, "raw-element", 4],
  [DATASETS, "hex-color", 2],
]);
const after = reportOf("2027-01-04", [
  [TOPICS, "light-slate-text", 1007],
  [TOPICS, "raw-element", 4],
  [TOPICS, "vague-error", 3],
  [TOPICS, "hex-color", 2],
]);

describe("changesTable", () => {
  it("lists what changed, the biggest change first, and where it happened", () => {
    expect(changesTable(before, after)).toBe(
      [
        "| Since 28 Dec 2026 | Change | Mostly in |",
        "| --- | ---: | --- |",
        "| Low-contrast texts | −8 | Datasets (−10) |",
        "| Vague error titles | +3 | Topics (+3) |",
        "| **All kinds** | **−5** | |",
      ].join("\n"),
    );
  });

  it("shows a 0 when the changes cancel each other out, and says when there are none", () => {
    const swapped = reportOf("2027-01-04", [[TOPICS, "vague-error", 1]]);
    const start = reportOf("2026-12-28", [[TOPICS, "raw-element", 1]]);

    expect(changesTable(start, swapped)).toContain(
      "| **All kinds** | **0** | |",
    );
    expect(changesTable(start, start)).toContain("| Nothing changed | 0 | |");
  });
});

describe("slackMessage", () => {
  it("fits the change, the biggest drop and the biggest rise in one line", () => {
    expect(slackMessage(before, after, "https://opik.test/d")).toBe(
      "*Design drift since 28 Dec 2026:* down by 5, to 1,016 places that don't follow our design system. Biggest drop: low-contrast texts (−8), mostly in Datasets. Biggest rise: vague error titles (+3), mostly in Topics. <https://opik.test/d|See the dashboards>",
    );
  });

  it("leaves out what didn't happen", () => {
    expect(slackMessage(after, before, "u")).toContain(
      " up by 5, to 1,021 places",
    );
    expect(slackMessage(before, before, "u")).toBe(
      "*Design drift since 28 Dec 2026:* still 1,021 places that don't follow our design system. <u|See the dashboards>",
    );
  });
});

describe("reportToCompareWith", () => {
  const answers = (...reports: object[][]) => {
    const call = vi.fn();
    for (const found of reports)
      call.mockResolvedValueOnce({
        content: found.map((metadata) => ({ metadata })),
      });
    return call;
  };
  const query = (call: ReturnType<typeof vi.fn>, n: number) =>
    Object.fromEntries(
      new URL(call.mock.calls[n][0], "https://opik.test").searchParams,
    );

  it("takes the newest report from a week ago or earlier, counted the same way", async () => {
    const call = answers([before]);

    expect(await reportToCompareWith(after, "p", call)).toBe(before);
    expect(call).toHaveBeenCalledTimes(1);
    expect(query(call, 0)).toEqual({
      project_id: "p",
      size: "1",
      to_time: "2026-12-29T00:00:00.000Z",
      filters: JSON.stringify([
        { field: "tags", operator: "contains", value: after.method },
      ]),
    });
  });

  it("takes the oldest report in the first week, and itself when it is alone", async () => {
    const call = answers([], [before]);

    expect(await reportToCompareWith(after, "p", call)).toBe(before);
    expect(query(call, 1)).toMatchObject({
      sorting: '[{"field":"start_time","direction":"ASC"}]',
    });
    expect(await reportToCompareWith(after, "p", answers([], []))).toBe(after);
  });
});
