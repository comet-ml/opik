#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import { existsSync, readFileSync, realpathSync, statSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { ARBITRARY, HEX, LIGHT_SLATE } from "./plugin.mjs";

export const FRONTEND_DIR = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "../..",
);
const CONFIG = ".oxlintrc.oort.json";
const SCRIPT_FILE = /\.(ts|tsx|js|jsx|mjs|cjs)$/;
const STYLE_FILE = /\.(css|scss|sass)$/;
const COMPONENT_FILE = /^[A-Z]\w*\.tsx$/;
const COPIES = [
  { kind: /(Badge|Tag|Chip|Pill)$/i, severity: "error" },
  { kind: /(Card|Button|Dialog)$/i, severity: "warning" },
];
const STYLE_CHECKS = [
  {
    pattern: HEX,
    check: "hex-color",
    message: (value) =>
      `Hand-written color ${value}. Use a token from tokens.md.`,
  },
  {
    pattern: ARBITRARY,
    check: "arbitrary-value",
    message: (value) =>
      `One-off Tailwind value ${value}. Use a token or a value from the scale, see tokens.md.`,
  },
  {
    pattern: LIGHT_SLATE,
    check: "light-slate-text",
    message: () => "Low-contrast text. Use text-muted-slate.",
  },
];
const IMPORT_SOURCE = /\bfrom\s+["']([^"']+)["']/g;
const IGNORE = /oort-ignore ([\w-]+):\s*(?!\*\/)\S/g;
const DEFAULT_BASES = ["origin/main", "upstream/main"];
const CUSTOM_PROPERTY = /^\s*--[\w-]+\s*:/;
const OXLINT_BATCH = 400;
// Short code like an import or '<button type="button"' repeats all over the app,
// so a deleted copy doesn't show that the added one was moved. At 20, the limit
// of git's --color-moved, new code in our merged PRs passed as moved.
const MOVED_MIN_CHARS = 40;
// A developer's own git settings can change how git prints paths and hunks,
// and a path that doesn't match hides every problem in that file.
const GIT_OUTPUT = [
  "core.quotePath=false",
  "diff.renames=true",
  "diff.interHunkContext=0",
].flatMap((setting) => ["-c", setting]);
// "git commit" sets these for the repo root. Git runs in a subfolder here, so it
// would take that folder for the root and list every tracked file as new.
export const GIT_ENV = {
  ...process.env,
  GIT_DIR: undefined,
  GIT_WORK_TREE: undefined,
};

const USAGE = `Usage: npm run lint:oort -- [--base <ref>] [--all-lines] [--json] [paths...]

Runs Oort's automatic design checks (.agents/skills/oort/checks.md) and reports
only the lines this change adds, compared with the merge-base of <ref> and HEAD
(lines it only moves don't count; default the newer of origin/main and upstream/main, else main, or $OORT_LINT_BASE).
Uncommitted and untracked files count.

  --base <ref>   compare with this ref instead
  --all-lines    report every line of the given paths (or of src) as if added
  --json         print the problems as JSON
  paths          check only these files and folders`;

export function isLintable(file) {
  return SCRIPT_FILE.test(file) || STYLE_FILE.test(file);
}

export function inScope(file) {
  return (
    file.startsWith("src/") &&
    !file.startsWith("src/ui/") &&
    !file.includes("/__tests__/") &&
    !/\.(test|spec|stories)\.[^/]+$/.test(file)
  );
}

export function parseDiff(diff) {
  const added = new Map();
  const removed = [];
  let file = null;
  let unread = 0;
  for (const line of diff.split("\n")) {
    // Added code can start with "++ ", which git prints as "+++ ", the same as
    // a file header. Only the counts in "@@" tell the two apart.
    if (unread > 0) {
      if (line.startsWith("\\")) continue;
      if (line.startsWith("-")) removed.at(-1).lines.push(line.slice(1).trim());
      unread--;
      continue;
    }
    if (line.startsWith("+++ ")) {
      // Git ends a path that has a space in it with a tab.
      const target = line.slice(4).replace(/\t$/, "");
      file = target === "/dev/null" ? null : target.replace(/^b\//, "");
      if (file) added.set(file, new Set());
      continue;
    }
    const hunk = /^@@ -\d+(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/.exec(line);
    if (!hunk) continue;
    const start = Number(hunk[2]);
    const count = Number(hunk[3] ?? 1);
    unread = Number(hunk[1] ?? 1) + count;
    removed.push({ file, lines: [] });
    for (let n = start; file && n < start + count; n++) added.get(file).add(n);
  }
  return { added, removed };
}

// A StatusTag that renders the shared Tag is reuse. Only a new one that imports
// no component of its own kind is a likely copy.
export function duplicateSeverity(file, text) {
  if (!inScope(file) || !COMPONENT_FILE.test(path.basename(file))) return null;
  const name = path.basename(file, ".tsx");
  const copy = COPIES.find(({ kind }) => kind.test(name));
  if (!copy) return null;
  const imported = Array.from(text.matchAll(IMPORT_SOURCE), ([, source]) =>
    source.split("/").pop(),
  );
  return imported.some((source) => copy.kind.test(source))
    ? null
    : copy.severity;
}

export function definesComponent(text, name) {
  return new RegExp(`\\b(const|function|class) ${name}\\b`).test(text);
}

export function importsFile(from, text, file) {
  return Array.from(text.matchAll(IMPORT_SOURCE), ([, source]) =>
    source.startsWith("@/")
      ? `src/${source.slice(2)}`
      : path.posix.join(path.posix.dirname(from), source),
  ).includes(file.replace(/\.tsx$/, ""));
}

// A component cut out of a page into its own file is not a new component. It is
// often rewritten on the way, so its code can't prove that. The page can: it
// lost the component and now imports it.
export function wasCutOut(file, removed, read) {
  const name = path.basename(file, ".tsx");
  return removed.some(
    ({ file: from, lines: gone }) =>
      from &&
      definesComponent(gone.join("\n"), name) &&
      importsFile(from, read(from), file),
  );
}

export function styleProblems(file, text) {
  return text.split("\n").flatMap((raw, index) => {
    if (CUSTOM_PROPERTY.test(raw)) return [];
    const line = raw.replace(/\/\*.*?\*\//g, "").replace(/(^|\s)\/\/.*$/, "");
    return STYLE_CHECKS.flatMap(({ pattern, check, message }) =>
      Array.from(line.matchAll(pattern), (match) => ({
        file,
        line: index + 1,
        column: match.index + 1,
        check,
        message: message(match[0]),
      })),
    );
  });
}

export function keepAdded(problems, addedLines) {
  return problems.filter((problem) =>
    addedLines.get(problem.file)?.has(problem.line),
  );
}

function movedChars(block, at, text, index, isAdded) {
  const matches = (step) =>
    block[at + step] !== undefined &&
    block[at + step] === text[index + step] &&
    isAdded(index + step + 1);
  let first = 0;
  let last = 0;
  while (matches(first - 1)) first--;
  while (matches(last + 1)) last++;
  return block
    .slice(at + first, at + last + 1)
    .join("")
    .replace(/[^\p{L}\p{N}]/gu, "").length;
}

// Each deleted line excuses one added line, so pasting it twice is still new.
export function dropMoved(problems, { added, removed }, read) {
  const places = new Map();
  removed.forEach(({ lines: block }, b) =>
    block.forEach((line, at) => {
      if (!places.has(line)) places.set(line, []);
      places.get(line).push({ block, at, key: `${b}:${at}` });
    }),
  );
  const usedBy = new Map();
  return problems.filter(({ file, line }) => {
    const text = read(file)
      .split("\n")
      .map((raw) => raw.trim());
    const isAdded = (n) => added.get(file).has(n);
    const from = (places.get(text[line - 1]) ?? []).find(
      ({ block, at, key }) =>
        (usedBy.get(key) ?? `${file}:${line}`) === `${file}:${line}` &&
        movedChars(block, at, text, line - 1, isAdded) >= MOVED_MIN_CHARS,
    );
    if (from) usedBy.set(from.key, `${file}:${line}`);
    return !from;
  });
}

function isOnlyComment(line) {
  return !line
    .replace(/\{?\/\*.*?\*\/\}?/g, "")
    .replace(/\/\/.*$/, "")
    .trim();
}

export function isIgnored({ line, check }, text) {
  const all = text.split("\n");
  const above = all[line - 2] ?? "";
  return [all[line - 1], isOnlyComment(above) ? above : ""].some((near) =>
    Array.from(near.matchAll(IGNORE)).some(([, name]) => name === check),
  );
}

function readSource(file) {
  return readFileSync(path.join(FRONTEND_DIR, file), "utf8");
}

function splitIgnored(problems) {
  const kept = problems.filter((p) => !isIgnored(p, readSource(p.file)));
  return { problems: kept, ignored: problems.length - kept.length };
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, {
    cwd: FRONTEND_DIR,
    encoding: "utf8",
    maxBuffer: 256 * 1024 * 1024,
    ...options,
  });
  if (result.error) throw result.error;
  return result;
}

function git(args) {
  const result = run("git", [...GIT_OUTPUT, ...args], { env: GIT_ENV });
  return result.status === 0 ? result.stdout.trim() : null;
}

function lines(output) {
  return output ? output.split("\n").filter(Boolean) : [];
}

function diffFrom(base, filter, ...format) {
  const output = git([
    "diff",
    `--diff-filter=${filter}`,
    ...format,
    "--relative",
    base,
    "--",
    "src",
  ]);
  if (output === null) throw new Error(`git diff from ${base} failed.`);
  return output;
}

function isCommit(ref) {
  return Boolean(git(["rev-parse", "--verify", "--quiet", `${ref}^{commit}`]));
}

function newestOf(commits) {
  return commits.reduce((newest, commit) =>
    git(["merge-base", "--is-ancestor", newest, commit]) === null
      ? newest
      : commit,
  );
}

// While main is being merged in, HEAD is still the branch without main's new
// lines, and measuring from it alone would count them as added by the branch.
function mergeBase(ref) {
  if (!isCommit(ref)) return null;
  const tips = isCommit("MERGE_HEAD") ? ["HEAD", "MERGE_HEAD"] : ["HEAD"];
  const bases = tips
    .map((tip) => git(["merge-base", ref, tip]))
    .filter(Boolean);
  return bases.length ? newestOf(bases) : ref;
}

// In a fork, origin/main is often older than upstream/main, and measuring from
// it would count upstream's newer lines as added by this branch.
function resolveBase(ref) {
  if (ref) return mergeBase(ref);
  const bases = DEFAULT_BASES.map(mergeBase).filter(Boolean);
  if (!bases.length) return mergeBase("main");
  return newestOf(bases);
}

function toFrontendPaths(arg, repoRoot) {
  const absolute = [
    path.resolve(process.cwd(), arg),
    path.resolve(repoRoot, arg),
  ].find((candidate) => existsSync(candidate));
  if (!absolute) throw new Error(`Not a file or folder: ${arg}`);
  const relative = path
    .relative(realpathSync(FRONTEND_DIR), realpathSync(absolute))
    .split(path.sep)
    .join("/");
  if (!statSync(absolute).isDirectory()) return [relative];
  return lines(
    git([
      "ls-files",
      "--cached",
      "--others",
      "--exclude-standard",
      "--",
      relative || ".",
    ]),
  ).filter(isLintable);
}

function runOxlint(files) {
  const problems = [];
  for (let i = 0; i < files.length; i += OXLINT_BATCH) {
    const batch = files.slice(i, i + OXLINT_BATCH);
    const result = run(path.join(FRONTEND_DIR, "node_modules/.bin/oxlint"), [
      "-c",
      CONFIG,
      "--format",
      "json",
      ...batch,
    ]);
    let report;
    try {
      report = JSON.parse(result.stdout);
    } catch {
      throw new Error(`oxlint failed:\n${result.stderr || result.stdout}`);
    }
    for (const diagnostic of report.diagnostics) {
      const span = diagnostic.labels[0]?.span;
      if (!diagnostic.code)
        throw new Error(
          `Cannot read ${diagnostic.filename}:${span?.line ?? 1}: ${diagnostic.message}`,
        );
      problems.push({
        file: diagnostic.filename,
        line: span?.line ?? 1,
        column: span?.column ?? 1,
        check: diagnostic.code.replace(/^oort\((.*)\)$/, "$1"),
        message: diagnostic.message,
      });
    }
  }
  return problems;
}

export function lintFiles(files) {
  const scripts = files.filter((file) => SCRIPT_FILE.test(file));
  const styles = files.filter((file) => STYLE_FILE.test(file));
  return [
    ...runOxlint(scripts),
    ...styles.flatMap((file) => styleProblems(file, readSource(file))),
  ];
}

function duplicateProblems(newFiles, removed) {
  return newFiles.flatMap((file) => {
    const severity = duplicateSeverity(file, readSource(file));
    if (!severity || wasCutOut(file, removed, readSource)) return [];
    const name = path.basename(file, ".tsx");
    return [
      {
        file,
        line: 1,
        column: 1,
        check: "duplicate-component",
        severity,
        message: `New ${name} that uses no shared component of its kind. Build it on the one components.md names for the job, or follow step 4 in the oort SKILL.md.`,
      },
    ];
  });
}

function parseArgs(argv) {
  const options = {
    base: process.env.OORT_LINT_BASE || null,
    allLines: false,
    json: false,
    files: [],
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--base") options.base = argv[++i];
    else if (arg === "--all-lines") options.allLines = true;
    else if (arg === "--json") options.json = true;
    else if (arg === "--help" || arg === "-h") options.help = true;
    else options.files.push(arg);
  }
  return options;
}

function collect(options, repoRoot) {
  const given = options.files
    .flatMap((arg) => toFrontendPaths(arg, repoRoot))
    .filter(inScope);
  if (options.allLines) {
    const files = options.files.length
      ? given
      : lines(git(["ls-files", "src"])).filter(inScope);
    return { base: null, ...splitIgnored(lintFiles(files)) };
  }

  if (process.env.CI && !options.base)
    return { skipped: "no base ref in CI (only pull requests are checked)" };
  const base = resolveBase(options.base);
  if (!base && options.base)
    throw new Error(
      `Cannot find the base ref ${options.base}. Pass --base <ref>.`,
    );
  if (!base)
    return {
      skipped:
        "no origin/main, upstream/main or main to compare with. Fetch main or pass --base <ref>",
    };

  const untracked = lines(
    git(["ls-files", "--others", "--exclude-standard", "src"]),
  );
  const edited = lines(diffFrom(base, "ACMR", "--name-only"));
  const changed = [...edited, ...untracked];
  const wanted = options.files.length ? new Set(given) : null;
  const files = changed.filter(
    (file) => inScope(file) && (!wanted || wanted.has(file)),
  );
  if (!files.length) return { base, problems: [] };

  const diff = parseDiff(
    diffFrom(
      base,
      "ACDMR",
      "-U0",
      "--no-color",
      "--no-ext-diff",
      "--src-prefix=a/",
      "--dst-prefix=b/",
    ),
  );
  const unknown = [...diff.added.keys()].find((file) => !edited.includes(file));
  if (unknown)
    throw new Error(`Cannot match a path in git's diff to a file: ${unknown}`);
  for (const file of untracked) {
    if (!files.includes(file)) continue;
    const count = readSource(file).split("\n").length;
    diff.added.set(
      file,
      new Set(Array.from({ length: count }, (_, i) => i + 1)),
    );
  }
  const newFiles = [...lines(diffFrom(base, "A", "--name-only")), ...untracked];
  return {
    base,
    ...splitIgnored([
      ...duplicateProblems(
        newFiles.filter((file) => files.includes(file)),
        diff.removed,
      ),
      ...dropMoved(keepAdded(lintFiles(files), diff.added), diff, readSource),
    ]),
  };
}

function escapeAnnotation(value, property = false) {
  const escaped = String(value)
    .replace(/%/g, "%25")
    .replace(/\r/g, "%0D")
    .replace(/\n/g, "%0A");
  return property ? escaped.replace(/:/g, "%3A").replace(/,/g, "%2C") : escaped;
}

function report({ problems, ignored = 0, skipped }, options, repoRoot) {
  const frontendFromRoot = path
    .relative(repoRoot, FRONTEND_DIR)
    .split(path.sep)
    .join("/");
  const shown = (file) =>
    frontendFromRoot ? `${frontendFromRoot}/${file}` : file;
  problems.sort(
    (a, b) =>
      a.file.localeCompare(b.file) || a.line - b.line || a.column - b.column,
  );

  if (options.json) {
    console.log(
      JSON.stringify(
        problems.map((p) => ({ severity: "error", ...p, file: shown(p.file) })),
        null,
        2,
      ),
    );
    if (skipped) console.error(`Oort checks skipped: ${skipped}.`);
    return;
  }
  if (skipped) {
    console.log(`Oort checks skipped: ${skipped}.`);
    return;
  }
  for (const p of problems) {
    const warning = p.severity === "warning";
    console.log(
      `${shown(p.file)}:${p.line}:${p.column}  ${p.check}${warning ? " (warning)" : ""}  ${p.message}`,
    );
    if (process.env.GITHUB_ACTIONS) {
      console.log(
        `::${warning ? "warning" : "error"} file=${escapeAnnotation(shown(p.file), true)},line=${p.line},col=${p.column},` +
          `title=${escapeAnnotation(`Oort ${p.check}`, true)}::${escapeAnnotation(p.message)}`,
      );
    }
  }
  if (ignored) console.log(`Kept on purpose with oort-ignore: ${ignored}.`);
  const errors = problems.filter(isError);
  const where = options.allLines ? "" : " on the lines this change adds";
  if (!errors.length) {
    console.log(`Oort checks: no problems${where}.`);
    return;
  }
  const byCheck = new Map();
  for (const p of errors) byCheck.set(p.check, (byCheck.get(p.check) ?? 0) + 1);
  const counts = [...byCheck].map(([check, n]) => `${check} ${n}`).join(", ");
  console.log(
    `\nOort checks: ${errors.length} problem${errors.length === 1 ? "" : "s"}${where} (${counts}).` +
      "\nEach check and its fix: .agents/skills/oort/checks.md",
  );
}

function isError(problem) {
  return problem.severity !== "warning";
}

function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    console.log(USAGE);
    return 0;
  }
  const repoRoot = git(["rev-parse", "--show-toplevel"]);
  if (!repoRoot) throw new Error("Not inside a git repository.");
  const result = collect(options, repoRoot);
  report({ problems: [], ...result }, options, repoRoot);
  return result.problems?.some(isError) ? 1 : 0;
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
