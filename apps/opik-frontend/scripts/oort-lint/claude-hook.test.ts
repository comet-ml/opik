import { execFileSync, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import {
  cpSync,
  mkdirSync,
  mkdtempSync,
  realpathSync,
  rmSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import {
  addHooks,
  describeProblems,
  isFrontendSource,
  removeHooks,
  skillLoaded,
} from "./claude-hook.mjs";

const FRONTEND_DIR = path.resolve(import.meta.dirname, "../..");

describe("isFrontendSource", () => {
  it("accepts lintable files under src only", () => {
    const at = (file: string) => path.join("/repo/apps/opik-frontend", file);
    const check = (file: string) =>
      isFrontendSource(at(file), "/repo/apps/opik-frontend");

    expect(check("src/pages/A.tsx")).toBe(true);
    expect(check("src/styles/a.scss")).toBe(true);
    expect(check("src/data/a.json")).toBe(false);
    expect(check("scripts/a.mjs")).toBe(false);
    expect(check("../../sdks/a.ts")).toBe(false);
    expect(isFrontendSource(undefined)).toBe(false);
  });
});

describe("skillLoaded", () => {
  it("finds the oort skill loaded or read in the transcript", () => {
    const call = (skill: string) =>
      JSON.stringify({
        message: {
          content: [{ type: "tool_use", name: "Skill", input: { skill } }],
        },
      });

    expect(skillLoaded(`${call("opik-frontend")}\n${call("oort")}\n`)).toBe(
      true,
    );
    expect(skillLoaded(`${call("oort-review")}\n`)).toBe(false);
    expect(
      skillLoaded(
        JSON.stringify({
          name: "Read",
          input: { file_path: "/repo/.agents/skills/oort/SKILL.md" },
        }),
      ),
    ).toBe(true);
    expect(skillLoaded("")).toBe(false);
  });
});

describe("describeProblems", () => {
  it("lists problems and caps the list", () => {
    const problems = Array.from({ length: 22 }, (_, i) => ({
      file: "apps/opik-frontend/src/A.tsx",
      line: i + 1,
      column: 3,
      check: "hex-color",
      message: "Hand-written color #fff.",
    }));

    const text = describeProblems(problems, "After this edit");

    expect(text).toContain("After this edit: 22 Oort check problems");
    expect(text).toContain("- apps/opik-frontend/src/A.tsx:1:3 hex-color:");
    expect(text).not.toContain("A.tsx:21:3");
    expect(text).toContain("- and 2 more");
  });
});

describe("addHooks and removeHooks", () => {
  it("adds the hooks once and removes only them", () => {
    const own = {
      permissions: { allow: ["Bash(ls)"] },
      hooks: {
        Stop: [{ hooks: [{ type: "command", command: "say done" }] }],
      },
    };

    const added = addHooks(addHooks(own));

    expect(Object.keys(added.hooks)).toEqual([
      "Stop",
      "PreToolUse",
      "PostToolUse",
    ]);
    expect(added.hooks.Stop).toHaveLength(2);
    expect(added.hooks.PostToolUse).toHaveLength(1);
    expect(added.hooks.PostToolUse[0].matcher).toBe("Edit|Write|MultiEdit");
    expect(removeHooks(added)).toEqual(own);
    expect(removeHooks(addHooks({}))).toEqual({});
  });
});

describe("claude-hook.mjs on a git repository", () => {
  let repo: string;
  const git = (...args: string[]) =>
    execFileSync(
      "git",
      [
        "-c",
        "user.name=t",
        "-c",
        "user.email=t@t",
        "-c",
        "commit.gpgsign=false",
        ...args,
      ],
      { cwd: repo, encoding: "utf8" },
    );
  const write = (file: string, text: string) => {
    const full = path.join(repo, file);
    mkdirSync(path.dirname(full), { recursive: true });
    writeFileSync(full, text);
    return full;
  };
  const hook = (event: string, input: object) => {
    const result = spawnSync(
      "node",
      ["apps/opik-frontend/scripts/oort-lint/claude-hook.mjs", event],
      {
        cwd: repo,
        encoding: "utf8",
        input: JSON.stringify(input),
        env: { ...process.env, CI: "", OORT_LINT_BASE: "" },
      },
    );
    return {
      status: result.status,
      output: result.stdout.trim() ? JSON.parse(result.stdout) : null,
    };
  };
  const edit = (sessionId: string, file: string) => ({
    session_id: sessionId,
    transcript_path: path.join(repo, "missing.jsonl"),
    hook_event_name: "PostToolUse",
    tool_name: "Edit",
    tool_input: { file_path: file },
  });

  beforeAll(() => {
    repo = mkdtempSync(path.join(os.tmpdir(), "oort-hook-"));
    const frontend = path.join(repo, "apps/opik-frontend");
    for (const file of [
      "scripts/oort-lint/plugin.mjs",
      "scripts/oort-lint/oort-lint.mjs",
      "scripts/oort-lint/claude-hook.mjs",
      ".oxlintrc.oort.json",
    ])
      cpSync(path.join(FRONTEND_DIR, file), path.join(frontend, file));
    symlinkSync(
      realpathSync(path.join(FRONTEND_DIR, "node_modules")),
      path.join(frontend, "node_modules"),
    );
    write(".gitignore", "node_modules\n");
    write("apps/opik-frontend/src/pages/A.tsx", "export const A = 1;\n");
    git("init", "-q", "-b", "main");
    git("add", "-A");
    git("commit", "-q", "--no-verify", "-m", "base");
  });

  afterAll(() => {
    rmSync(repo, { recursive: true, force: true });
  });

  it("stays quiet after a clean edit and outside the frontend", () => {
    const session = randomUUID();
    const clean = write(
      "apps/opik-frontend/src/pages/Clean.tsx",
      'export const C = () => <div className="text-muted-slate">c</div>;\n',
    );
    const elsewhere = write("sdks/a.ts", 'export const x = "#fff";\n');

    expect(hook("after-edit", edit(session, clean))).toEqual({
      status: 0,
      output: null,
    });
    expect(hook("after-edit", edit(session, elsewhere))).toEqual({
      status: 0,
      output: null,
    });
  });

  it("tells Claude about problems on added lines after an edit", () => {
    const session = randomUUID();
    const file = write(
      "apps/opik-frontend/src/pages/A.tsx",
      'export const A = 1;\nexport const B = () => <div style={{ color: "#fff" }} />;\n',
    );

    const { status, output } = hook("after-edit", edit(session, file));

    expect(status).toBe(0);
    expect(output.decision).toBe("block");
    expect(output.reason).toMatch(
      /apps\/opik-frontend\/src\/pages\/A\.tsx:2:\d+ hex-color/,
    );
  });

  it("checks the session's files once when Claude stops", () => {
    const session = randomUUID();
    const file = write(
      "apps/opik-frontend/src/pages/S.tsx",
      'export const S = () => <div className="w-[13px]" />;\n',
    );
    hook("after-edit", edit(session, file));
    const stop = (active: boolean) =>
      hook("stop", { session_id: session, stop_hook_active: active });

    expect(stop(false).output.reason).toContain("Before you finish");
    expect(stop(false).output.reason).toMatch(/S\.tsx:1:\d+ arbitrary-value/);
    expect(stop(true).output).toBeNull();
    expect(hook("stop", { session_id: randomUUID() }).output).toBeNull();
  });

  it("reminds Claude to load the skill once per session", () => {
    const session = randomUUID();
    const file = path.join(repo, "apps/opik-frontend/src/pages/A.tsx");
    const before = (input: object = {}) =>
      hook("before-edit", {
        ...edit(session, file),
        hook_event_name: "PreToolUse",
        ...input,
      });

    expect(before().output.hookSpecificOutput.additionalContext).toContain(
      "oort skill",
    );
    expect(before().output).toBeNull();

    const loaded = write(
      "loaded.jsonl",
      `${JSON.stringify({ message: { content: [{ type: "tool_use", name: "Skill", input: { skill: "oort" } }] } })}\n`,
    );
    expect(
      before({ session_id: randomUUID(), transcript_path: loaded }).output,
    ).toBeNull();
  });

  it("does nothing when the frontend dependencies are missing", () => {
    rmSync(path.join(repo, "apps/opik-frontend/node_modules"));
    const file = write(
      "apps/opik-frontend/src/pages/N.tsx",
      'export const N = "#000";\n',
    );

    expect(hook("after-edit", edit(randomUUID(), file))).toEqual({
      status: 0,
      output: null,
    });
  });
});
