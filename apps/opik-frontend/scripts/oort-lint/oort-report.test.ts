import { describe, expect, it } from "vitest";
import {
  CHECKS,
  areaOf,
  buildReport,
  lookalikeKind,
  partOf,
  splitKept,
  toMarkdown,
  toProductSummary,
} from "./oort-report.mjs";
import plugin from "./plugin.mjs";

describe("CHECKS", () => {
  it("covers every lint rule, so no place is left out of the report", () => {
    expect(CHECKS.map(({ check }) => check).sort()).toEqual(
      Object.keys(plugin.rules).sort(),
    );
  });
});

describe("areaOf", () => {
  it("names a v2 page by its folder", () => {
    expect(areaOf("src/v2/pages/ExperimentsPage/table/Cell.tsx")).toBe(
      "ExperimentsPage",
    );
  });

  it("names shared and pages-shared code by their first folder", () => {
    expect(areaOf("src/shared/ColoredTag/ColoredTag.tsx")).toBe(
      "shared/ColoredTag",
    );
    expect(areaOf("src/v2/pages-shared/traces/TraceDetails/Panel.tsx")).toBe(
      "pages-shared/traces",
    );
  });

  it("uses the top two folders for everything else", () => {
    expect(areaOf("src/plugins/comet/billing/Page.tsx")).toBe("plugins/comet");
    expect(areaOf("src/v2/layout/SideBar/SideBar.tsx")).toBe("v2/layout");
    expect(areaOf("src/constants/colors.ts")).toBe("constants");
    expect(areaOf("src/App.tsx")).toBe("src");
  });

  it("keeps a file that sits directly in a folder in that folder's area", () => {
    expect(areaOf("src/v2/pages/routes.tsx")).toBe("v2/pages");
    expect(areaOf("src/shared/utils.ts")).toBe("shared");
  });
});

describe("lookalikeKind", () => {
  const PLAIN = 'import React from "react";';

  it("sorts components that use no shared one into pill-like and wrappers", () => {
    expect(lookalikeKind("src/shared/ColoredTag/ColoredTag.tsx", PLAIN)).toBe(
      "pill_like",
    );
    expect(
      lookalikeKind("src/v2/pages/TopicsPage/TopicMetaChip.tsx", PLAIN),
    ).toBe("pill_like");
    expect(lookalikeKind("src/v2/pages/X/DeleteRuleDialog.tsx", PLAIN)).toBe(
      "wrappers",
    );
  });

  it("ignores a component built on a shared one, or kept on purpose", () => {
    const file = "src/shared/ColoredTag/ColoredTag.tsx";

    expect(lookalikeKind(file, 'import { Tag } from "@/ui/tag";')).toBeNull();
    expect(
      lookalikeKind(
        file,
        `// oort-ignore duplicate-component: a map pin\n${PLAIN}`,
      ),
    ).toBeNull();
  });

  it("ignores base components, hooks and helpers", () => {
    expect(lookalikeKind("src/ui/badge.tsx", PLAIN)).toBeNull();
    expect(lookalikeKind("src/ui/Badge.tsx", PLAIN)).toBeNull();
    expect(lookalikeKind("src/hooks/useTag.ts", PLAIN)).toBeNull();
    expect(lookalikeKind("src/lib/generateTag.ts", PLAIN)).toBeNull();
  });
});

describe("splitKept", () => {
  it("takes lines with an oort-ignore comment out of the problems", () => {
    const kept = { file: "src/a.tsx", line: 2, check: "hex-color" };
    const other = { file: "src/a.tsx", line: 3, check: "hex-color" };
    const texts = {
      "src/a.tsx": "// oort-ignore hex-color: brand logo\n#fff\n#000",
    };

    expect(splitKept([kept, other], texts)).toEqual({
      kept: [kept],
      problems: [other],
    });
  });
});

type Problem = ReturnType<typeof problem> & { source: string };

const problem = (file: string, check: string, message = "") => ({
  file,
  line: 1,
  column: 1,
  check,
  message,
});

function sampleReport() {
  return buildReport({
    sha: "c44610e38f0000000000000000000000000000ab",
    date: "2026-12-23",
    problems: [
      problem("src/v2/pages/SignalsPage/A.tsx", "hex-color"),
      problem("src/v2/pages/SignalsPage/A.tsx", "arbitrary-value"),
      problem("src/v2/pages/SignalsPage/B.tsx", "arbitrary-value"),
      problem(
        "src/v2/pages-shared/traces/C.tsx",
        "outgoing-component",
        "Loader is on its way out. Use Skeleton instead.",
      ),
      problem(
        "src/v2/pages-shared/traces/D.tsx",
        "outgoing-component",
        "Sheet is on its way out. Use ResizableSidePanel instead.",
      ),
      problem(
        "src/shared/E/E.tsx",
        "outgoing-component",
        "Loader is on its way out. Use Skeleton instead.",
      ),
      problem("src/shared/E/E.tsx", "duplicate-component"),
    ],
    lineCounts: {
      "src/v2/pages/SignalsPage/A.tsx": 100,
      "src/v2/pages/SignalsPage/B.tsx": 100,
      "src/v2/pages-shared/traces/C.tsx": 300,
      "src/v2/pages-shared/traces/D.tsx": 300,
      "src/shared/E/E.tsx": 200,
      "src/lib/clean.ts": 1000,
    },
    lookalikes: [
      {
        file: "src/v2/pages/TopicsPage/TopicMetaChip.tsx",
        kind: "pill_like",
      },
      { file: "src/shared/ColoredTag/ColoredTag.tsx", kind: "pill_like" },
      { file: "src/v2/pages/X/DeleteRuleDialog.tsx", kind: "wrappers" },
    ],
    kept: [problem("src/a.tsx", "hex-color")],
  });
}

describe("buildReport", () => {
  it("counts every design check, including the ones with no hits", () => {
    const report = sampleReport();
    expect(report.method).toBe("oort-lint-v1");
    expect(report.totals).toEqual({
      "arbitrary-value": 2,
      "light-slate-text": 0,
      "raw-element": 0,
      "vague-error": 0,
      "outgoing-component": 3,
      "hex-color": 1,
      "wrong-term": 0,
      "browser-dialog": 0,
      "removed-component": 0,
    });
    expect(report.total).toBe(6);
  });

  it("works out the rate per 1,000 lines over every checked line", () => {
    const report = sampleReport();
    expect(report.files_checked).toBe(6);
    expect(report.lines_checked).toBe(2000);
    expect(report.per_1k_lines).toBe(3);
  });

  it("leaves files the lint doesn't check out of the line count", () => {
    const base = sampleReport();
    const withData = buildReport({
      sha: base.sha,
      date: base.date,
      problems: [problem("src/lib/clean.ts", "hex-color")],
      lineCounts: {
        "src/lib/clean.ts": 1000,
        "src/data/model_prices.json": 100000,
        "src/assets/logo.svg": 500,
      },
    });
    expect(withData.files_checked).toBe(1);
    expect(withData.lines_checked).toBe(1000);
    expect(withData.per_1k_lines).toBe(1);
    expect(withData.top_areas).toEqual([
      { area: "lib", hits: 1, lines: 1000, per_1k_lines: 1 },
    ]);
  });

  it("ranks areas by hits and leaves out areas with none", () => {
    expect(sampleReport().top_areas).toEqual([
      { area: "SignalsPage", hits: 3, lines: 200, per_1k_lines: 15 },
      { area: "pages-shared/traces", hits: 2, lines: 600, per_1k_lines: 3.33 },
      { area: "shared/E", hits: 1, lines: 200, per_1k_lines: 5 },
    ]);
    expect(sampleReport().areas_with_hits).toBe(3);
  });

  it("breaks down outgoing imports by component", () => {
    expect(sampleReport().outgoing).toEqual({
      total: 3,
      by_component: { Loader: 2, Sheet: 1 },
    });
    expect(sampleReport().removed).toEqual({ total: 0, by_component: {} });
  });

  it("lists look-alike files and lines kept on purpose", () => {
    const report = sampleReport();
    expect(report.lookalike_files).toEqual({
      total: 3,
      pill_like: [
        "src/shared/ColoredTag/ColoredTag.tsx",
        "src/v2/pages/TopicsPage/TopicMetaChip.tsx",
      ],
      wrappers: ["src/v2/pages/X/DeleteRuleDialog.tsx"],
    });
    expect(report.kept_on_purpose).toEqual({
      total: 1,
      by_check: { "hex-color": 1 },
      places: [{ file: "src/a.tsx", line: 1, check: "hex-color" }],
    });
  });
});

const busyReport = () =>
  buildReport({
    sha: "c44610e38f0000000000000000000000000000ab",
    date: "2026-12-23",
    problems: [
      ...Array(30).fill(
        problem("src/v2/pages/SignalsPage/A.tsx", "light-slate-text"),
      ),
      ...Array(40).fill(
        problem("src/v2/pages-shared/traces/C.tsx", "arbitrary-value"),
      ),
      ...Array(10).fill(problem("src/shared/E/E.tsx", "hex-color")),
    ],
    lineCounts: {
      "src/v2/pages/SignalsPage/A.tsx": 1000,
      "src/v2/pages-shared/traces/C.tsx": 8000,
      "src/shared/E/E.tsx": 1000,
    },
  });

describe("partOf", () => {
  it("groups folders into the parts of Opik people know", () => {
    expect(
      ["LogsPage", "api/traces", "pages-shared/traces"].map(partOf),
    ).toEqual(Array(3).fill("Logs and traces"));
    expect(["DatasetsPage", "api/datasets"].map(partOf)).toEqual([
      "Datasets",
      "Datasets",
    ]);
    expect(partOf("SignalsPage")).toBe("Diagnostics");
    expect(partOf("pages-shared/feedback-scores")).toBe("Feedback scores");
    expect(["lib", "constants", "shared/Loader"].map(partOf)).toEqual(
      Array(3).fill("Shared parts"),
    );
  });
});

describe("breakdown", () => {
  const breakdownOf = (check: string, found: Partial<Problem>[]) =>
    buildReport({
      sha: "c44610e38f",
      date: "2026-12-23",
      problems: found.map((fields) => ({
        ...problem("src/v2/pages/TopicsPage/A.tsx", check),
        ...fields,
      })),
      lineCounts: { "src/v2/pages/TopicsPage/A.tsx": 100 },
    }).breakdown[check];

  it("sorts sizes by what they change, with the rest last", () => {
    const sizes = ["bg-[url(a)]", "bg-[url(b)]", "max-w-[3px]", "w-[1px]"];
    const more = ["min-h-[2px]", "text-[13px]", "px-[3px]", "gap-[3px]"];
    expect(
      breakdownOf(
        "arbitrary-value",
        [...sizes, ...more].map((value) => ({
          message: `One-off Tailwind value ${value}. Use a token.`,
        })),
      ).kinds,
    ).toEqual([
      ["gaps", 2],
      ["widths", 2],
      ["heights", 1],
      ["text sizes", 1],
      ["others", 2],
    ]);
  });

  it("tells the two vague titles apart by the code they are in", () => {
    expect(
      breakdownOf("vague-error", [
        { source: '"Error",' },
        { source: '"Something went wrong. Please try again."' },
        { source: '"Error", description: message' },
      ]).kinds,
    ).toEqual([
      ["Error", 2],
      ["Something went wrong", 1],
    ]);
  });

  it("counts files and parts of Opik", () => {
    expect(
      breakdownOf("hex-color", [
        {},
        { file: "src/lib/colors.ts" },
        { file: "src/lib/colors.ts" },
      ]),
    ).toEqual({
      files: 2,
      kinds: [],
      parts: [
        ["Shared parts", 2],
        ["Topics", 1],
      ],
    });
  });
});

describe("toProductSummary", () => {
  it("says what the number means and which parts stand out for their size", () => {
    const summary = toProductSummary(busyReport());
    expect(summary).toContain(
      "**80 places in Opik don't follow our design system.** They are not bugs.",
    );
    expect(summary).toContain("**That is 8 per 1,000 lines of code.**");
    expect(summary).toContain("- **30** pale grey texts and icons");
    expect(summary).toContain(
      "- **Diagnostics:** 30 places, 3.8 times the average",
    );
    expect(summary).toContain("of those with at least 25 places");
    expect(summary).not.toContain("Logs and traces");
  });

  it("leaves out empty sections", () => {
    const summary = toProductSummary(sampleReport());
    expect(summary).not.toContain("What users can notice");
    expect(summary).not.toContain("the most for their size");
  });

  it("uses no code names", () => {
    expect(toProductSummary(busyReport())).not.toMatch(
      /`|src\/|Page\b|pages-shared|light-slate|arbitrary|\bsha\b/,
    );
  });
});

describe("toMarkdown", () => {
  it("lists each kind, and the parts that are worst for their size first", () => {
    const markdown = toMarkdown(busyReport());
    expect(markdown).toContain("Checked on 23 Dec 2026.");
    expect(markdown).toContain("| Hand-typed colors | 10 |");
    expect(markdown).toContain(
      "| Diagnostics | 30 | 30 | 3.8× |\n| Logs and traces | 40 | 5 | 0.6× |\n",
    );
    expect(markdown).not.toContain("| Shared parts |");
  });

  it("lists every part with enough places, not only the first ten", () => {
    const files = Array.from(
      { length: 12 },
      (_, i) => `src/v2/pages/Part${i}Page/A.tsx`,
    );
    const markdown = toMarkdown(
      buildReport({
        sha: "c44610e38f",
        date: "2026-12-23",
        problems: files.flatMap((file) =>
          Array(25).fill(problem(file, "hex-color")),
        ),
        lineCounts: Object.fromEntries(files.map((file) => [file, 1000])),
      }),
    );
    expect(markdown.match(/\| 25 \| 25 \| 1\.0× \|/g)).toHaveLength(12);
  });

  it("keeps the details for engineers in the last section", () => {
    const [, engineers] = toMarkdown(sampleReport()).split(
      "### For the frontend team",
    );
    expect(engineers).toContain("Commit `c44610e38f`");
    expect(engineers).toContain("SignalsPage 3, pages-shared/traces 2");
    expect(engineers).toContain("Old loaders and panels: Loader 2, Sheet 1.");
    expect(engineers).toContain("2 badges, tags, chips or pills, and 1 cards");
    expect(engineers).toContain("comment, not counted above: 1.");
  });
});
