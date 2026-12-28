#!/usr/bin/env node
import { spawnSync } from "node:child_process";
import {
  existsSync,
  mkdirSync,
  readFileSync,
  realpathSync,
  statSync,
  writeFileSync,
} from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const FRONTEND_DIR = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "../..",
);
const REPO_DIR = path.resolve(FRONTEND_DIR, "../..");
const LINT = path.join(FRONTEND_DIR, "scripts/oort-lint/oort-lint.mjs");
const LINTED = /\.(ts|tsx|js|jsx|css|scss|sass)$/;
const MAX_SHOWN = 20;
const LINT_TIMEOUT_MS = 20_000;
const GIT_TIMEOUT_MS = 5_000;
const HOOK_PATH = "apps/opik-frontend/scripts/oort-lint/claude-hook.mjs";
const EDIT_TOOLS = "Edit|Write|MultiEdit";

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
  if (!file || !LINTED.test(file)) return false;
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
      `- and ${problems.length - MAX_SHOWN} more: run npm run lint:oort in apps/opik-frontend`,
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
  return path.join(os.tmpdir(), "oort-claude-hooks", `${safe}.json`);
}

function readState(sessionId) {
  try {
    return JSON.parse(readFileSync(statePath(sessionId), "utf8"));
  } catch {
    return { startedAt: null, reminded: false, files: {} };
  }
}

function writeState(sessionId, state) {
  try {
    mkdirSync(path.dirname(statePath(sessionId)), { recursive: true });
    writeFileSync(statePath(sessionId), JSON.stringify(state));
  } catch {
    return;
  }
}

export function lint(files) {
  if (!files.length || !existsSync(LINT)) return [];
  const result = spawnSync(process.execPath, [LINT, "--json", ...files], {
    cwd: FRONTEND_DIR,
    encoding: "utf8",
    timeout: LINT_TIMEOUT_MS,
    env: { ...process.env, CI: "" },
  });
  if (result.error || (result.status !== 0 && result.status !== 1)) return [];
  try {
    const problems = JSON.parse(result.stdout);
    return Array.isArray(problems) ? problems : [];
  } catch {
    return [];
  }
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

function uncommittedFiles() {
  const result = spawnSync(
    "git",
    ["status", "--porcelain", "-z", "-uall", "--no-renames", "--", "src"],
    { cwd: FRONTEND_DIR, encoding: "utf8", timeout: GIT_TIMEOUT_MS },
  );
  if (result.error || result.status !== 0) return [];
  return result.stdout
    .split("\0")
    .filter(Boolean)
    .map((entry) => path.join(REPO_DIR, entry.slice(3)))
    .filter((file) => isFrontendSource(file));
}

function changedSinceStart({ startedAt }) {
  if (!startedAt) return [];
  return uncommittedFiles().filter((file) => modifiedAt(file) > startedAt);
}

function needsReminder(input, state) {
  return !state.reminded && !skillLoaded(readTranscript(input.transcript_path));
}

// A resumed session keeps its id, and its earlier edits still count.
export function sessionStart(input) {
  const state = readState(input.session_id);
  if (!state.startedAt)
    writeState(input.session_id, { ...state, startedAt: Date.now() });
  return null;
}

export function beforeEdit(input) {
  if (!isFrontendSource(editedFile(input))) return null;
  const state = readState(input.session_id);
  const remind = needsReminder(input, state);
  if (!state.reminded)
    writeState(input.session_id, { ...state, reminded: true });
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
  const state = readState(input.session_id);
  writeState(input.session_id, {
    ...state,
    files: { ...state.files, [absolute]: modifiedAt(absolute) },
  });
  const problems = lint([absolute]);
  if (!problems.length) return null;
  return {
    decision: "block",
    reason: describeProblems(problems, "After this edit"),
  };
}

export function afterCommand(input) {
  const state = readState(input.session_id);
  if (!state.startedAt) return sessionStart(input);
  const changed = changedSinceStart(state).filter(
    (file) => state.files[file] !== modifiedAt(file),
  );
  if (!changed.length) return null;
  const remind = needsReminder(input, state);
  writeState(input.session_id, {
    ...state,
    reminded: true,
    files: {
      ...state.files,
      ...Object.fromEntries(changed.map((file) => [file, modifiedAt(file)])),
    },
  });
  const problems = lint(changed);
  if (problems.length)
    return {
      decision: "block",
      reason: [
        describeProblems(problems, "After this command"),
        ...(remind ? [REMINDER] : []),
      ].join("\n"),
    };
  if (!remind) return null;
  return {
    hookSpecificOutput: {
      hookEventName: "PostToolUse",
      additionalContext: REMINDER,
    },
  };
}

// A command that changed a file and then failed never reaches afterCommand, so
// the changed files are looked up again here.
export function beforeStop(input) {
  if (input.stop_hook_active) return null;
  const state = readState(input.session_id);
  const files = new Set([
    ...Object.keys(state.files).filter((file) => existsSync(file)),
    ...changedSinceStart(state),
  ]);
  const problems = lint([...files]);
  if (!problems.length) return null;
  return {
    decision: "block",
    reason: describeProblems(problems, "Before you finish"),
  };
}

function hookCommand(event) {
  return `f="$CLAUDE_PROJECT_DIR/${HOOK_PATH}"; [ -f "$f" ] && node "$f" ${event} || true`;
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
  { name: "Stop", event: "stop", timeout: 60 },
];

function isOurs(entry) {
  return entry.hooks?.some((hook) => hook.command?.includes(HOOK_PATH));
}

export function removeHooks(settings) {
  const hooks = { ...settings.hooks };
  for (const name of Object.keys(hooks)) {
    hooks[name] = hooks[name].filter((entry) => !isOurs(entry));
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
  path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)
) {
  try {
    main(process.argv[2]);
  } catch (error) {
    console.error(`Oort hook skipped: ${error.message}`);
  }
}
