#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import {
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  realpathSync,
  renameSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { stripVTControlCharacters } from "node:util";
import { isLintable } from "./oort-lint.mjs";

const FRONTEND_DIR = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "../..",
);
const REPO_DIR = path.resolve(FRONTEND_DIR, "../..");
const LINT = path.join(FRONTEND_DIR, "scripts/oort-lint/oort-lint.mjs");
const NEEDED = [
  LINT,
  path.join(FRONTEND_DIR, "node_modules/.bin/oxlint"),
  path.join(REPO_DIR, ".git"),
];
const STATE_DIR = path.join(os.homedir(), ".cache/oort-claude-hooks");
const STATE_MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000;
const MAX_SHOWN = 20;
const MAX_FAILURE_LENGTH = 500;
const LINT_TIMEOUT_MS = 20_000;
const GIT_TIMEOUT_MS = 5_000;
const HOOK_PATH = "apps/opik-frontend/scripts/oort-lint/claude-hook.mjs";
const EDIT_TOOLS = "Edit|Write|MultiEdit";
const LINT_BY_HAND = "npm run lint:oort in apps/opik-frontend";
const COMMAND_START = `f="$CLAUDE_PROJECT_DIR/${HOOK_PATH}"; `;

const USAGE = `Usage: node ${HOOK_PATH} <install|uninstall>

Turns the Oort Claude Code hooks on or off for this checkout, in
.claude/settings.local.json (personal, not committed):

  - before the first frontend edit of a session, remind Claude to load the oort skill
  - after each frontend edit, also one made from the terminal, run the Oort checks
    on the lines the branch adds and tell Claude what to fix
  - when Claude finishes, check every file it changed once more`;

const REMINDER =
  "This session is editing Opik frontend code. Load the oort skill " +
  "(.agents/skills/oort/SKILL.md) before writing UI code, if you have not already.";

// Node loads this script by its real path, so a file reached through a
// symlink (macOS /var is /private/var) must be compared by its real path too.
export function realPath(file) {
  const absolute = path.resolve(file);
  try {
    return realpathSync(absolute);
  } catch {
    const parent = path.dirname(absolute);
    return parent === absolute
      ? absolute
      : path.join(realPath(parent), path.basename(absolute));
  }
}

export function isFrontendSource(file, frontendDir = FRONTEND_DIR) {
  if (!file || !isLintable(file)) return false;
  const relative = path.relative(path.join(frontendDir, "src"), file);
  return !relative.startsWith("..") && !path.isAbsolute(relative);
}

export function skillLoaded(transcript) {
  return (
    /"name"\s*:\s*"Skill"[^\n]*"skill"\s*:\s*"oort"/.test(transcript) ||
    /"file_path"\s*:\s*"[^"\n]*skills\/oort\/SKILL\.md"/.test(transcript)
  );
}

export function describeProblems(problems, intro) {
  const errors = problems.filter((p) => p.severity !== "warning").length;
  const shown = problems
    .slice(0, MAX_SHOWN)
    .map(
      (p) =>
        `- ${p.file}:${p.line}:${p.column} ${p.check}${p.severity === "warning" ? " (warning)" : ""}: ${p.message}`,
    );
  if (problems.length > MAX_SHOWN)
    shown.push(
      `- and ${problems.length - MAX_SHOWN} more: run ${LINT_BY_HAND}`,
    );
  return [
    `${intro}: ${problems.length} Oort check ${problems.length === 1 ? "problem" : "problems"}` +
      `${errors < problems.length ? ` (${problems.length - errors} warnings)` : ""} on lines this branch adds.`,
    ...shown,
    "Fix them the way .agents/skills/oort/checks.md says. If one is a false alarm or has a good reason to stay, tell the user. Don't work around the check or add an oort-ignore comment unless the user agrees.",
  ].join("\n");
}

function statePath(sessionId) {
  const safe = String(sessionId || "unknown").replace(/[^\w-]/g, "_");
  return path.join(STATE_DIR, `${safe}.json`);
}

function readState(sessionId) {
  try {
    return JSON.parse(readFileSync(statePath(sessionId), "utf8"));
  } catch {
    return { startedAt: null, reminded: false, files: {} };
  }
}

// Claude can run several tools at once, so another hook may have saved its own
// notes since this one started. Read them again and change only what is new.
function updateState(sessionId, { files, ...changes }) {
  const state = readState(sessionId);
  return writeState(sessionId, {
    ...state,
    ...changes,
    files: { ...state.files, ...files },
  });
}

function writeState(sessionId, state) {
  try {
    mkdirSync(STATE_DIR, { recursive: true, mode: 0o700 });
    const partial = `${statePath(sessionId)}.${process.pid}`;
    writeFileSync(partial, JSON.stringify(state));
    renameSync(partial, statePath(sessionId));
    return null;
  } catch (error) {
    return error.message;
  }
}

function removeOldStates() {
  if (!existsSync(STATE_DIR)) return;
  const oldest = Date.now() - STATE_MAX_AGE_MS;
  for (const name of readdirSync(STATE_DIR)) {
    const file = path.join(STATE_DIR, name);
    if (modifiedAt(file) < oldest) rmSync(file, { force: true });
  }
}

function canCheck() {
  return NEEDED.every((file) => existsSync(file));
}

export function lint(files) {
  if (!files.length || !canCheck()) return { problems: [] };
  const result = spawnSync(process.execPath, [LINT, "--json", ...files], {
    cwd: FRONTEND_DIR,
    encoding: "utf8",
    timeout: LINT_TIMEOUT_MS,
    env: { ...process.env, CI: "" },
  });
  if (result.error) return { problems: [], failure: result.error.message };
  const skipped = /^Oort checks skipped.*/m.exec(result.stderr);
  if (skipped) return { problems: [], failure: skipped[0] };
  try {
    return { problems: JSON.parse(result.stdout) };
  } catch {
    const reason =
      stripVTControlCharacters(result.stderr).trim() ||
      `exit code ${result.status}`;
    return { problems: [], failure: reason.slice(0, MAX_FAILURE_LENGTH) };
  }
}

function describeFailure(input, failure) {
  if (!failure) return null;
  if (readState(input.session_id).failureShown) return null;
  updateState(input.session_id, { failureShown: true });
  return {
    systemMessage:
      "The Oort checks couldn't run, so this change was not checked. " +
      `To see why, run ${LINT_BY_HAND}.\n${failure}`,
  };
}

function readTranscript(file) {
  try {
    return readFileSync(file, "utf8");
  } catch {
    return "";
  }
}

function editedFile(input) {
  const file = input.tool_input?.file_path;
  return file ? realPath(file) : null;
}

function modifiedAt(file) {
  return statSync(file, { throwIfNoEntry: false })?.mtimeMs ?? null;
}

function git(...args) {
  const result = spawnSync("git", args, {
    cwd: FRONTEND_DIR,
    encoding: "utf8",
    timeout: GIT_TIMEOUT_MS,
  });
  if (result.error) throw result.error;
  if (result.status !== 0)
    throw new Error(result.stderr.trim() || `git ${args[0]} failed`);
  return result.stdout;
}

function uncommittedFiles() {
  return git(
    "status",
    "--porcelain",
    "-z",
    "-uall",
    "--no-renames",
    "--",
    "src",
  )
    .split("\0")
    .map((entry) => entry.slice(3));
}

// One command can change a file and commit it, and then git status is clean.
function filesCommittedSince(startedAt) {
  return git(
    "log",
    `--since=@${Math.floor(startedAt / 1000)}`,
    "--format=",
    "--name-only",
    "--no-renames",
    "-z",
    "HEAD",
    "--not",
    "--remotes=*/main",
    "--",
    "src",
  ).split("\0");
}

function changedSinceStart({ startedAt }) {
  if (!startedAt || !canCheck()) return { files: [] };
  try {
    const files = new Set([
      ...uncommittedFiles(),
      ...filesCommittedSince(startedAt),
    ]);
    return {
      files: [...files]
        .filter(Boolean)
        .map((file) => path.join(REPO_DIR, file))
        .filter(
          (file) => isFrontendSource(file) && modifiedAt(file) > startedAt,
        ),
    };
  } catch (error) {
    return { files: [], failure: error.message.slice(0, MAX_FAILURE_LENGTH) };
  }
}

function needsReminder(input, state) {
  return !state.reminded && !skillLoaded(readTranscript(input.transcript_path));
}

// A resumed session keeps its id, and its earlier edits still count.
export function sessionStart(input) {
  if (readState(input.session_id).startedAt) return null;
  const failure = updateState(input.session_id, { startedAt: Date.now() });
  if (failure)
    return {
      systemMessage:
        `The Oort hooks can't save their notes in ${STATE_DIR}, so changes ` +
        `made from the terminal are not checked in this session.\n${failure}`,
    };
  removeOldStates();
  return null;
}

export function beforeEdit(input) {
  if (!isFrontendSource(editedFile(input))) return null;
  const state = readState(input.session_id);
  const remind = needsReminder(input, state);
  if (!state.reminded) updateState(input.session_id, { reminded: true });
  if (!remind) return null;
  return {
    hookSpecificOutput: {
      hookEventName: "PreToolUse",
      additionalContext: REMINDER,
    },
  };
}

export function afterEdit(input) {
  const absolute = editedFile(input);
  if (!isFrontendSource(absolute)) return null;
  updateState(input.session_id, {
    files: { [absolute]: modifiedAt(absolute) },
  });
  const { problems, failure } = lint([absolute]);
  if (!problems.length) return describeFailure(input, failure);
  return {
    decision: "block",
    reason: describeProblems(problems, "After this edit"),
  };
}

export function afterCommand(input) {
  const state = readState(input.session_id);
  if (!state.startedAt) {
    sessionStart(input);
    return null;
  }
  const found = changedSinceStart(state);
  const changed = found.files.filter(
    (file) => state.files[file] !== modifiedAt(file),
  );
  if (!changed.length) return describeFailure(input, found.failure);
  const remind = needsReminder(input, state);
  updateState(input.session_id, {
    reminded: true,
    files: Object.fromEntries(changed.map((file) => [file, modifiedAt(file)])),
  });
  const { problems, failure } = lint(changed);
  if (problems.length)
    return {
      decision: "block",
      reason: [
        describeProblems(problems, "After this command"),
        ...(remind ? [REMINDER] : []),
      ].join("\n"),
    };
  const failed = describeFailure(input, failure);
  if (!remind) return failed;
  return {
    ...failed,
    hookSpecificOutput: {
      hookEventName: input.hook_event_name,
      additionalContext: REMINDER,
    },
  };
}

// A command left running in the background can change files after afterCommand
// looked, so the changed files are looked up again here.
export function beforeStop(input) {
  if (input.stop_hook_active) return null;
  const state = readState(input.session_id);
  const found = changedSinceStart(state);
  const files = new Set([
    ...Object.keys(state.files).filter((file) => existsSync(file)),
    ...found.files,
  ]);
  const { problems, failure } = lint([...files]);
  if (!problems.length) return describeFailure(input, failure ?? found.failure);
  return {
    decision: "block",
    reason: describeProblems(problems, "Before you finish"),
  };
}

function hookCommand(event) {
  return `${COMMAND_START}[ -f "$f" ] && node "$f" ${event} || true`;
}

const HOOKS = [
  { name: "SessionStart", event: "session-start", timeout: 10 },
  {
    name: "PreToolUse",
    matcher: EDIT_TOOLS,
    event: "before-edit",
    timeout: 10,
  },
  {
    name: "PostToolUse",
    matcher: EDIT_TOOLS,
    event: "after-edit",
    timeout: 30,
  },
  {
    name: "PostToolUse",
    matcher: "Bash",
    event: "after-command",
    timeout: 30,
  },
  {
    name: "PostToolUseFailure",
    matcher: "Bash",
    event: "after-command",
    timeout: 30,
  },
  { name: "Stop", event: "stop", timeout: 60 },
];

function isOurs(hook) {
  return hook.command?.startsWith(COMMAND_START);
}

function withoutOurs(entry) {
  if (!entry.hooks?.some(isOurs)) return [entry];
  const own = entry.hooks.filter((hook) => !isOurs(hook));
  return own.length ? [{ ...entry, hooks: own }] : [];
}

export function removeHooks(settings) {
  const hooks = { ...settings.hooks };
  for (const name of Object.keys(hooks)) {
    hooks[name] = hooks[name].flatMap(withoutOurs);
    if (!hooks[name].length) delete hooks[name];
  }
  const result = { ...settings, hooks };
  if (!Object.keys(hooks).length) delete result.hooks;
  return result;
}

export function addHooks(settings) {
  const cleaned = removeHooks(settings);
  const hooks = { ...cleaned.hooks };
  for (const { name, matcher, event, timeout } of HOOKS) {
    hooks[name] = [
      ...(hooks[name] ?? []),
      {
        ...(matcher ? { matcher } : {}),
        hooks: [{ type: "command", command: hookCommand(event), timeout }],
      },
    ];
  }
  return { ...cleaned, hooks };
}

function updateSettings(change) {
  const file = path.join(REPO_DIR, ".claude/settings.local.json");
  const current = existsSync(file)
    ? JSON.parse(readFileSync(file, "utf8"))
    : {};
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, `${JSON.stringify(change(current), null, 2)}\n`);
  return path.relative(process.cwd(), file);
}

const EVENTS = {
  "session-start": sessionStart,
  "before-edit": beforeEdit,
  "after-edit": afterEdit,
  "after-command": afterCommand,
  stop: beforeStop,
};

function main(command) {
  if (command === "install") {
    const file = updateSettings(addHooks);
    console.log(
      `Oort hooks on in ${file}. They start with your next Claude Code session.`,
    );
    return;
  }
  if (command === "uninstall") {
    const file = updateSettings(removeHooks);
    console.log(`Oort hooks off in ${file}.`);
    return;
  }
  const handler = EVENTS[command];
  if (!handler) {
    console.log(USAGE);
    return;
  }
  let input;
  try {
    input = JSON.parse(readFileSync(0, "utf8"));
  } catch {
    return;
  }
  const output = handler(input);
  if (output) console.log(JSON.stringify(output));
}

if (
  process.argv[1] &&
  realPath(process.argv[1]) === fileURLToPath(import.meta.url)
) {
  try {
    main(process.argv[2]);
  } catch (error) {
    console.error(`Oort hook skipped: ${error.message}`);
  }
}
