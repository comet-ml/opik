#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import { readFileSync, realpathSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  FRONTEND_DIR,
  duplicateSeverity,
  inScope,
  isIgnored,
  isLintable,
  lintFiles,
} from "./oort-lint.mjs";

// Opik charts each method as its own series: bump this whenever a rule or the
// counting changes, or the chart shows a jump that no code change caused.
export const METHOD = "oort-lint-v1";
const TOP_AREAS = 15;

export const CHECKS = [
  {
    check: "arbitrary-value",
    label: "One-off sizes",
    means:
      "Sizes picked by hand, so screens don't quite match. Example: a box exactly 312 pixels wide.",
  },
  {
    check: "light-slate-text",
    label: "Low-contrast text",
    means:
      "Grey text that is too light for some people to read. We have a darker grey for this.",
  },
  {
    check: "raw-element",
    label: "Hand-built controls",
    means:
      "Buttons and tables that don't use our shared ones. They can look and work differently, and they miss future design updates.",
  },
  {
    check: "vague-error",
    label: "Vague errors",
    means:
      "Errors that don't say what failed or what to do. Example: 'Something went wrong'.",
  },
  {
    check: "outgoing-component",
    label: "Old components",
    means:
      "Old loaders, side panels and dialogs we're replacing. New screens should use the new ones.",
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
      "Labels with an old or wrong name. Example: 'Agent insights' instead of 'Diagnostics'.",
  },
  {
    check: "browser-dialog",
    label: "Browser pop-ups",
    means: "Plain browser pop-ups instead of an Opik dialog.",
  },
  {
    check: "removed-component",
    label: "Removed components",
    means: "Components we stopped using. This should stay at 0.",
  },
];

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

const number = (n) => n.toLocaleString("en-US");

export function toMarkdown(report) {
  const rows = CHECKS.map(
    ({ check, label, means }) =>
      `| ${label} | ${number(report.totals[check])} | ${means} |`,
  );
  const areas = report.top_areas
    .slice(0, 10)
    .map(
      ({ area, hits, per_1k_lines }) =>
        `| ${area} | ${number(hits)} | ${per_1k_lines} |`,
    );
  const outgoing = Object.entries(report.outgoing.by_component)
    .sort((a, b) => b[1] - a[1])
    .map(([name, n]) => `${name} ${n}`)
    .join(", ");
  return [
    "## Design drift on main",
    "",
    `${report.date}, commit \`${report.sha.slice(0, 10)}\`. Counted with Oort's design checks on the frontend code, leaving out the base components in \`src/ui\`, tests and stories.`,
    "",
    `**${number(report.total)} places** in the code don't follow the design system: about **${report.per_1k_lines} per 1,000 lines** of code.`,
    "",
    "| What | Places | What it means |",
    "| --- | ---: | --- |",
    ...rows,
    "",
    "### Where it is",
    "",
    "| Area | Places | Per 1,000 lines |",
    "| --- | ---: | ---: |",
    ...areas,
    "",
    "### Also",
    "",
    `- ${report.lookalike_files.pill_like.length} badge, tag, chip or pill components that use no shared one. Oort plans one Tag, one Chip and one Badge.`,
    `- ${report.lookalike_files.wrappers.length} card, button or dialog components that use no shared one.`,
    `- ${report.outgoing.total} uses of components on their way out${outgoing ? ` (${outgoing})` : ""}.`,
    `- Kept on purpose with an \`oort-ignore\` comment, and not counted above: ${report.kept_on_purpose.total}.`,
    "",
    "Each check and its fix: `.agents/skills/oort/checks.md`.",
    "",
  ].join("\n");
}

function git(args) {
  const result = spawnSync("git", args, {
    cwd: FRONTEND_DIR,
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
    ...splitKept(lintFiles(files), texts),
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
