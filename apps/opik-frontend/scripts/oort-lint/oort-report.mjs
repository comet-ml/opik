#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import { readFileSync, realpathSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  FRONTEND_DIR,
  GIT_ENV,
  duplicateSeverity,
  inScope,
  isIgnored,
  isLintable,
  lintFiles,
} from "./oort-lint.mjs";

// Numbers from two methods can't be compared: bump this whenever a rule or the
// counting changes. The charts don't tell methods apart, so they show a jump.
export const METHOD = "oort-lint-v2";
const TOP_AREAS = 15;
const TOP_FOLDERS = 5;
export const MIN_PLACES_FOR_RATE = 25;
const STANDS_OUT = 1.5;

export const CHECKS = [
  {
    check: "arbitrary-value",
    label: "One-off sizes",
    means:
      "Mostly sizes set by hand instead of a standard one. Example: a box exactly 312 pixels wide. One is hard to notice, but many together make screens look uneven.",
  },
  {
    check: "light-slate-text",
    label: "Low-contrast texts",
    means:
      "Pale grey text and icons, hard to see in light mode. We have a darker grey for this.",
    noticed: "pale grey texts and icons that are hard to see in light mode",
  },
  {
    check: "raw-element",
    label: "Hand-built controls",
    means:
      "Buttons and a few tables that aren't our shared ones. They can look and work differently, and they miss future design updates.",
    noticed: "buttons and tables that can look or work differently",
  },
  {
    check: "vague-error",
    label: "Vague error titles",
    means:
      "Errors with a title that says nothing, mostly 'Error'. The details are usually in the line below, but the title should say what failed.",
    noticed: "error messages with a title that says nothing",
  },
  {
    check: "outgoing-component",
    label: "Old loaders/panels",
    means:
      "Loading spinners and side panels we're replacing. They still work, but new screens should use the new ones.",
  },
  {
    check: "hex-color",
    label: "Hand-typed colors",
    means:
      "Colors typed in by hand, not taken from our palette. They don't change when the palette does, and they can look wrong in dark mode.",
  },
  {
    check: "wrong-term",
    label: "Wrong words",
    means:
      "Wording that breaks our rules, like 'NA' for 'N/A'. Also old names, like 'Agent Insights' for 'Diagnostics'.",
    noticed: "words we don't use, such as 'NA' for 'N/A'",
  },
  {
    check: "browser-dialog",
    label: "Browser pop-ups",
    means: "Plain browser pop-ups instead of an Opik dialog.",
    summaryOnly: true,
  },
  {
    check: "removed-component",
    label: "Removed components",
    means: "Parts we stopped using. This should stay at 0.",
    summaryOnly: true,
  },
];

const PARTS = {
  "Agent playground": ["AgentRunnerPage"],
  "Annotation queues": ["AnnotationQueuePage", "SMEFlowPage"],
  "Cloud-only parts": ["plugins/comet"],
  Dashboards: ["DashboardPage", "ProjectDashboardsPage", "shared/Dashboard"],
  Datasets: ["pages-shared/DatasetVersionSelectBox"],
  Diagnostics: ["SignalsPage", "api/signals"],
  Experiments: ["CompareExperimentsPage", "shared/UpdateExperimentDialog"],
  Filters: [
    "shared/filter-chips",
    "shared/FiltersButton",
    "shared/FiltersContent",
  ],
  "Getting started": ["GetStartedPage", "pages-shared/onboarding"],
  Guardrails: ["api/guardrail-policies"],
  "Logs and traces": ["LogsPage", "api/traces", "pages-shared/traces"],
  "Menu and page frame": ["v2/layout"],
  "Online evaluation": ["api/automations", "pages-shared/automations"],
  "Optimization runs": [
    "OptimizationPage",
    "OptimizationsPage",
    "api/optimizations",
    "pages-shared/optimizations",
  ],
  "Prompt and model editors": ["pages-shared/llm"],
  "Prompt library": ["PromptPage", "PromptsPage", "api/prompts"],
  "Prompt playground": ["PlaygroundPage", "api/playground"],
};
const PART_OF = Object.fromEntries(
  Object.entries(PARTS).flatMap(([part, areas]) =>
    areas.map((area) => [area, part]),
  ),
);

export function partOf(area) {
  if (PART_OF[area]) return PART_OF[area];
  if (!/Page$|^api\/|^pages-shared\//.test(area)) return "Shared parts";
  const words = area
    .split("/")
    .pop()
    .replace(/Page$/, "")
    .replace(/([a-z])([A-Z])/g, "$1 $2")
    .replaceAll("-", " ")
    .toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

const SIZE_KINDS = [
  [/^(min-|max-)?w$/, "widths"],
  [/^(min-|max-)?h$/, "heights"],
  [/^text$/, "text sizes"],
  [/^([pm][xytrbl]?|gap)$/, "gaps"],
];
const OLD_COMPONENTS = {
  Loader: "loading spinners",
  Sheet: "side panels",
  SideDialog: "side panels",
  MorphDialog: "dialogs",
};

// What one problem is, in words a person outside engineering knows.
const KIND_OF = {
  "arbitrary-value": ({ message }) => {
    const [, utility] = message.match(/([a-z-]+)-\[/) ?? [];
    return SIZE_KINDS.find(([regex]) => regex.test(utility))?.[1] ?? "others";
  },
  "raw-element": ({ message }) =>
    message.includes("<table>") ? "tables" : "buttons",
  "vague-error": ({ source }) =>
    /^.?Something went wrong/.test(source) ? "Something went wrong" : "Error",
  "outgoing-component": ({ message }) =>
    OLD_COMPONENTS[message.split(" ")[0]] ?? "others",
  "wrong-term": ({ message }) => message.match(/^"([^"]+)"/)?.[1] ?? "others",
};

export function areaOf(file) {
  const parts = file.split("/");
  if (parts[1] === "v2" && parts[2] === "pages" && parts.length > 4)
    return parts[3];
  if (parts[1] === "shared" && parts.length > 3) return `shared/${parts[2]}`;
  if (parts[1] === "v2" && parts[2] === "pages-shared" && parts.length > 4)
    return `pages-shared/${parts[3]}`;
  const dirs = parts.slice(1, -1);
  return dirs.length ? dirs.slice(0, 2).join("/") : "src";
}

// The path a developer gives to `lint:oort --all-lines`. The API hooks are one
// folder here: each of theirs has only a few places.
export function folderOf(file) {
  const area = areaOf(file).startsWith("api/") ? "api" : areaOf(file);
  return file.slice(0, file.indexOf(area) + area.length);
}

export function lookalikeKind(file, text) {
  if (isIgnored({ line: 1, check: "duplicate-component" }, text)) return null;
  const severity = duplicateSeverity(file, text);
  if (severity === "error") return "pill_like";
  if (severity === "warning") return "wrappers";
  return null;
}

export function splitKept(problems, texts) {
  const kept = problems.filter((p) => isIgnored(p, texts[p.file]));
  return { kept, problems: problems.filter((p) => !kept.includes(p)) };
}

function per1k(hits, lines) {
  return lines ? Math.round((hits / lines) * 1000 * 100) / 100 : 0;
}

function rankBy(items, keyOf) {
  return Object.entries(countBy(items, keyOf)).sort(
    ([a, n], [b, m]) =>
      (a === "others") - (b === "others") || m - n || a.localeCompare(b),
  );
}

function countBy(items, keyOf) {
  const counts = {};
  for (const item of items) {
    const key = keyOf(item);
    counts[key] = (counts[key] ?? 0) + 1;
  }
  return counts;
}

export function buildReport({
  sha,
  date,
  problems,
  lineCounts,
  lookalikes = [],
  kept = [],
}) {
  const totals = Object.fromEntries(CHECKS.map(({ check }) => [check, 0]));
  for (const problem of problems) {
    if (Object.hasOwn(totals, problem.check)) totals[problem.check] += 1;
  }
  const total = Object.values(totals).reduce((sum, n) => sum + n, 0);
  // Data files such as the generated model price JSON are tens of thousands of
  // lines; counting them would move the rate with no change to the code.
  const counted = Object.entries(lineCounts).filter(([file]) =>
    isLintable(file),
  );
  const linesChecked = counted.reduce((sum, [, n]) => sum + n, 0);

  const areas = new Map();
  for (const [file, lines] of counted) {
    const area = areas.get(areaOf(file)) ?? { hits: 0, lines: 0 };
    area.lines += lines;
    areas.set(areaOf(file), area);
  }
  for (const problem of problems) {
    if (!Object.hasOwn(totals, problem.check)) continue;
    const area = areas.get(areaOf(problem.file)) ?? { hits: 0, lines: 0 };
    area.hits += 1;
    areas.set(areaOf(problem.file), area);
  }
  const ranked = [...areas]
    .filter(([, area]) => area.hits > 0)
    .map(([area, { hits, lines }]) => ({
      area,
      hits,
      lines,
      per_1k_lines: per1k(hits, lines),
    }))
    .sort((a, b) => b.hits - a.hits || a.area.localeCompare(b.area));

  const parts = new Map();
  for (const [area, { hits, lines }] of areas) {
    const part = parts.get(partOf(area)) ?? { hits: 0, lines: 0 };
    part.hits += hits;
    part.lines += lines;
    parts.set(partOf(area), part);
  }
  const partsByRate = [...parts]
    .filter(([, { hits }]) => hits >= MIN_PLACES_FOR_RATE)
    .map(([part, { hits, lines }]) => ({
      part,
      hits,
      lines,
      per_1k_lines: per1k(hits, lines),
    }))
    .sort((a, b) => b.per_1k_lines - a.per_1k_lines);
  const breakdown = Object.fromEntries(
    CHECKS.map(({ check }) => {
      const found = problems.filter((p) => p.check === check);
      return [
        check,
        {
          files: new Set(found.map(({ file }) => file)).size,
          kinds: KIND_OF[check] ? rankBy(found, KIND_OF[check]) : [],
          parts: rankBy(found, ({ file }) => partOf(areaOf(file))),
        },
      ];
    }),
  );

  const componentOf = (problem) => problem.message.split(" ")[0];
  const outgoing = problems.filter((p) => p.check === "outgoing-component");
  const removed = problems.filter((p) => p.check === "removed-component");
  const filesOf = (wanted) =>
    lookalikes
      .filter(({ kind }) => kind === wanted)
      .map(({ file }) => file)
      .sort();

  return {
    sha,
    date,
    method: METHOD,
    files_checked: counted.length,
    lines_checked: linesChecked,
    total,
    per_1k_lines: per1k(total, linesChecked),
    totals,
    areas_with_hits: ranked.length,
    top_areas: ranked.slice(0, TOP_AREAS),
    top_folders: rankBy(
      problems.filter(({ check }) => Object.hasOwn(totals, check)),
      ({ file }) => folderOf(file),
    ).slice(0, TOP_FOLDERS),
    parts_by_rate: partsByRate,
    breakdown,
    outgoing: {
      total: outgoing.length,
      by_component: countBy(outgoing, componentOf),
    },
    removed: {
      total: removed.length,
      by_component: countBy(removed, componentOf),
    },
    lookalike_files: {
      total: lookalikes.length,
      pill_like: filesOf("pill_like"),
      wrappers: filesOf("wrappers"),
    },
    kept_on_purpose: {
      total: kept.length,
      by_check: countBy(kept, ({ check }) => check),
      places: kept.map(({ file, line, check }) => ({ file, line, check })),
    },
  };
}

export const number = (n) => n.toLocaleString("en-US");

export const readableDate = (date) =>
  new Date(date).toLocaleDateString("en-GB", {
    day: "numeric",
    month: "short",
    year: "numeric",
    timeZone: "UTC",
  });

const comparedWithAverage = (part, report) =>
  part.per_1k_lines / report.per_1k_lines;

function overview(report) {
  const noticed = CHECKS.filter(
    ({ check, noticed }) => noticed && report.totals[check],
  ).map(
    ({ check, noticed }) => `- **${number(report.totals[check])}** ${noticed}`,
  );
  return [
    `**${number(report.total)} places in Opik don't follow our design system.** They are not bugs. Many are small, such as a box with an unusual width.`,
    "",
    `**That is ${report.per_1k_lines} per 1,000 lines of code.** This is the number to follow, because the total also grows when Opik grows. Lower is better. There is no target yet.`,
    ...(noticed.length
      ? ["", "**What users can notice**", "", ...noticed]
      : []),
  ];
}

export function toProductSummary(report) {
  const standOut = report.parts_by_rate
    .filter((part) => comparedWithAverage(part, report) >= STANDS_OUT)
    .slice(0, 3)
    .map(
      (part) =>
        `- **${part.part}:** ${number(part.hits)} places, ${comparedWithAverage(part, report).toFixed(1)} times the average`,
    );
  return [
    ...overview(report),
    ...(standOut.length
      ? [
          "",
          `**Parts of Opik with the most for their size**, of those with at least ${MIN_PLACES_FOR_RATE} places`,
          "",
          ...standOut,
        ]
      : []),
    "",
    "**Is it getting better?** One check can't tell. Compare the Mismatch rate score with earlier checks.",
    "",
    "**What each number means**",
    "",
    ...CHECKS.filter(({ summaryOnly }) => !summaryOnly).map(
      ({ label, means }) => `- **${label}:** ${means}`,
    ),
    "",
    "The Feedback scores tab says what each number is made of, and where most of it is.",
  ].join("\n");
}

export function toMarkdown(report) {
  const rows = CHECKS.map(
    ({ check, label, means }) =>
      `| ${label} | ${number(report.totals[check])} | ${means} |`,
  );
  const areas = report.parts_by_rate.map(
    (part) =>
      `| ${part.part} | ${number(part.hits)} | ${part.per_1k_lines} | ${comparedWithAverage(part, report).toFixed(1)}× |`,
  );
  const folders = report.top_areas
    .slice(0, 10)
    .map(({ area, hits }) => `${area} ${number(hits)}`)
    .join(", ");
  const outgoing = Object.entries(report.outgoing.by_component)
    .sort((a, b) => b[1] - a[1])
    .map(([name, n]) => `${name} ${n}`)
    .join(", ");
  return [
    "## Design drift in Opik",
    "",
    `Checked on ${readableDate(report.date)}.`,
    "",
    ...overview(report),
    "",
    "### All kinds",
    "",
    "| Kind | Places | What it means |",
    "| --- | ---: | --- |",
    ...rows,
    "",
    ...(areas.length
      ? [
          "### Where it is",
          "",
          `Parts of Opik with at least ${MIN_PLACES_FOR_RATE} places, the most for their size first.`,
          "",
          "| Part of Opik | Places | Per 1,000 lines | Compared with average |",
          "| --- | ---: | ---: | ---: |",
          ...areas,
          "",
        ]
      : []),
    "### For the frontend team",
    "",
    `- Commit \`${report.sha.slice(0, 10)}\`. Base components in \`src/ui\`, tests and stories are left out.`,
    ...(folders ? [`- Folders with the most places: ${folders}.`] : []),
    ...(outgoing ? [`- Old loaders and panels: ${outgoing}.`] : []),
    `- Possible copies of shared components, not counted above: ${report.lookalike_files.pill_like.length} badges, tags, chips or pills, and ${report.lookalike_files.wrappers.length} cards, buttons or dialogs.`,
    `- Kept on purpose with an \`oort-ignore\` comment, not counted above: ${report.kept_on_purpose.total}.`,
    "- Each check and its fix: `.agents/skills/oort/checks.md`.",
    "",
  ].join("\n");
}

function git(args) {
  const result = spawnSync("git", args, {
    cwd: FRONTEND_DIR,
    env: GIT_ENV,
    encoding: "utf8",
    maxBuffer: 256 * 1024 * 1024,
  });
  if (result.error) throw result.error;
  if (result.status !== 0)
    throw new Error(result.stderr || `git ${args[0]} failed`);
  return result.stdout.trim();
}

function parseArgs(argv) {
  const options = { json: null, markdown: null };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--json") options.json = argv[++i];
    else if (argv[i] === "--markdown") options.markdown = argv[++i];
    else if (argv[i] === "--help" || argv[i] === "-h") options.help = true;
    else throw new Error(`Unknown argument: ${argv[i]}`);
  }
  return options;
}

function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    console.log(
      "Usage: node scripts/oort-lint/oort-report.mjs [--json <file>] [--markdown <file>]\n\n" +
        "Counts every place in src that breaks Oort's automatic design checks and writes\n" +
        "a JSON report and a plain-words summary. Without --markdown the summary is printed.",
    );
    return 0;
  }
  const files = git(["ls-files", "src"]).split("\n").filter(inScope);
  const texts = Object.fromEntries(
    files.map((file) => [
      file,
      readFileSync(path.join(FRONTEND_DIR, file), "utf8"),
    ]),
  );
  const lineCounts = Object.fromEntries(
    files.map((file) => [
      file,
      texts[file].replace(/\n$/, "").split("\n").length,
    ]),
  );
  const report = buildReport({
    sha: git(["rev-parse", "HEAD"]),
    date: new Date().toISOString().slice(0, 10),
    ...splitKept(
      lintFiles(files).map((problem) => ({
        ...problem,
        source: texts[problem.file]
          .split("\n")
          [problem.line - 1].slice(problem.column - 1),
      })),
      texts,
    ),
    lineCounts,
    lookalikes: files
      .map((file) => ({ file, kind: lookalikeKind(file, texts[file]) }))
      .filter(({ kind }) => kind),
  });
  const markdown = toMarkdown(report);
  if (options.json)
    writeFileSync(options.json, `${JSON.stringify(report, null, 2)}\n`);
  if (options.markdown) writeFileSync(options.markdown, markdown);
  else console.log(markdown);
  return 0;
}

if (
  process.argv[1] &&
  realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)
) {
  try {
    process.exitCode = main();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 2;
  }
}
