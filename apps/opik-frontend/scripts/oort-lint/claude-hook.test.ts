import { execFileSync, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import {
  chmodSync,
  cpSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  realpathSync,
  rmSync,
  statSync,
  symlinkSync,
  utimesSync,
  writeFileSync,
} from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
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
    expect(check("src/lib/a.mjs")).toBe(true);
    expect(check("src/lib/a.cjs")).toBe(true);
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
    expect(text).toContain("unless the user agrees");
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

    expect(Object.keys(added.hooks).sort()).toEqual([
      "PostToolUse",
      "PostToolUseFailure",
      "PreToolUse",
      "SessionStart",
      "Stop",
    ]);
    expect(added.hooks.Stop).toHaveLength(2);
    expect(
      added.hooks.PostToolUse.map(
        (entry: { matcher: string }) => entry.matcher,
      ),
    ).toEqual(["Edit|Write|MultiEdit", "Bash"]);
    expect(added.hooks.PostToolUseFailure[0].matcher).toBe("Bash");
    expect(removeHooks(added)).toEqual(own);
    expect(removeHooks(addHooks({}))).toEqual({});
  });

  it("keeps the user's command in one of its entries, or one that calls the script", () => {
    const mine = {
      type: "command",
      command:
        "node ~/wrap.mjs apps/opik-frontend/scripts/oort-lint/claude-hook.mjs",
    };
    const settings = addHooks({ hooks: { Stop: [{ hooks: [mine] }] } });
    settings.hooks.PreToolUse[0].hooks.push(mine);

    expect(removeHooks(settings)).toEqual({
      hooks: {
        PreToolUse: [{ matcher: "Edit|Write|MultiEdit", hooks: [mine] }],
        Stop: [{ hooks: [mine] }],
      },
    });
  });
});

describe("claude-hook.mjs on a git repository", { timeout: 30_000 }, () => {
  let repo: string;
  let home: string;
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
        env: {
          ...process.env,
          CI: "",
          OORT_LINT_BASE: "",
          HOME: home,
          USERPROFILE: home,
        },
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

  beforeEach(() => {
    home = mkdtempSync(path.join(os.tmpdir(), "oort-home-"));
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

  afterEach(() => {
    rmSync(repo, { recursive: true, force: true });
    rmSync(home, { recursive: true, force: true });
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

  describe("after a terminal command", () => {
    const BAD = 'export const X = () => <div className="w-[17px]" />;\n';
    const start = () => {
      const session = randomUUID();
      hook("session-start", { session_id: session });
      return session;
    };
    const command = (session: string, event = "PostToolUse") =>
      hook("after-command", {
        session_id: session,
        transcript_path: path.join(repo, "missing.jsonl"),
        hook_event_name: event,
        tool_name: "Bash",
        tool_input: { command: "python3 edit.py" },
      }).output;

    it("reports a file the command changed, once, also when it is staged", () => {
      write("apps/opik-frontend/src/pages/Before.tsx", BAD);
      const session = start();
      write("apps/opik-frontend/src/pages/Cmd.tsx", BAD);
      git("add", "-A");

      const { reason } = command(session);

      expect(reason).toContain("After this command");
      expect(reason).toMatch(/Cmd\.tsx:1:\d+ arbitrary-value/);
      expect(reason).not.toContain("Before.tsx");
      expect(reason).toContain("Load the oort skill");
      expect(command(session)).toBeNull();
    });

    it("finds a file in a new folder", () => {
      const session = start();
      write("apps/opik-frontend/src/brand-new/New.tsx", BAD);

      expect(command(session).reason).toContain("brand-new/New.tsx:1");
    });

    it("finds a file that the same command changed and committed", () => {
      git("checkout", "-q", "-b", "feature");
      write("apps/opik-frontend/src/pages/Earlier.tsx", BAD);
      git("add", "-A");
      git("commit", "-q", "--no-verify", "-m", "before the session");
      const session = start();
      write("apps/opik-frontend/src/pages/Committed.tsx", BAD);
      git("add", "-A");
      git("commit", "-q", "--no-verify", "-m", "more");

      const { reason } = command(session);

      expect(reason).toMatch(/Committed\.tsx:1:\d+ arbitrary-value/);
      expect(reason).not.toContain("Earlier.tsx");
      expect(command(session)).toBeNull();
      expect(hook("stop", { session_id: session }).output.reason).toMatch(
        /Committed\.tsx:1:\d+ arbitrary-value/,
      );
    });

    it("ignores older commits of a branch that is checked out during the session", () => {
      git("checkout", "-q", "-b", "older");
      write("apps/opik-frontend/src/pages/Older.tsx", BAD);
      git("add", "-A");
      vi.stubEnv("GIT_COMMITTER_DATE", "2026-01-01T00:00:00Z");
      git("commit", "-q", "--no-verify", "-m", "last year");
      vi.unstubAllEnvs();
      git("checkout", "-q", "main");
      const session = start();
      git("checkout", "-q", "older");

      expect(command(session)).toBeNull();
    });

    it("ignores commits that came from main", () => {
      const session = start();
      write("apps/opik-frontend/src/pages/Theirs.tsx", "export const T = 1;\n");
      git("add", "-A");
      git("commit", "-q", "--no-verify", "-m", "a teammate's change");
      git("update-ref", "refs/remotes/origin/main", "HEAD");

      expect(command(session)).toBeNull();
    });

    it("reports what a failed command changed", () => {
      const session = start();
      write("apps/opik-frontend/src/pages/Failed.tsx", BAD);

      expect(command(session, "PostToolUseFailure").reason).toMatch(
        /Failed\.tsx:1:\d+ arbitrary-value/,
      );

      write("apps/opik-frontend/src/pages/Ok.tsx", "export const Ok = 1;\n");
      expect(command(session, "PostToolUseFailure")).toBeNull();
    });

    it("when Claude stops, also checks files changed after the last command", () => {
      const session = start();
      expect(command(session)).toBeNull();
      write("apps/opik-frontend/src/pages/Background.tsx", BAD);

      expect(hook("stop", { session_id: session }).output.reason).toMatch(
        /Background\.tsx:1:\d+ arbitrary-value/,
      );
    });

    it("doesn't repeat what an edit already reported", () => {
      const session = start();
      const file = write("apps/opik-frontend/src/pages/Edited.tsx", BAD);
      expect(hook("after-edit", edit(session, file)).output).not.toBeNull();

      expect(command(session)).toBeNull();
    });

    it("only reminds about the skill after a clean change", () => {
      const session = start();
      expect(command(session)).toBeNull();
      write(
        "apps/opik-frontend/src/pages/Fine.tsx",
        "export const Fine = 1;\n",
      );

      expect(command(session).hookSpecificOutput).toEqual({
        hookEventName: "PostToolUse",
        additionalContext: expect.stringContaining("oort skill"),
      });
      expect(command(session)).toBeNull();
    });

    describe("while an edit runs at the same time", () => {
      const LATER = "apps/opik-frontend/src/pages/Later.tsx";
      // Stands in for git and runs a whole edit, with its hook, in the middle
      // of the command's own hook: after it read its notes, before it saves.
      const editDuringCommand = (session: string) => {
        const realGit = execFileSync("which", ["git"], {
          encoding: "utf8",
        }).trim();
        const input = write(
          "bin/input.json",
          JSON.stringify(edit(session, path.join(repo, LATER))),
        );
        const text = write("bin/later.txt", BAD);
        const fake = write(
          "bin/git",
          `#!/bin/sh
if [ "$1" = log ] && mkdir "${repo}/bin/once" 2>/dev/null; then
  cp "${text}" "${repo}/${LATER}"
  node "${repo}/apps/opik-frontend/scripts/oort-lint/claude-hook.mjs" after-edit < "${input}" > "${repo}/bin/edit.json"
fi
exec "${realGit}" "$@"
`,
        );
        chmodSync(fake, 0o755);
        vi.stubEnv("PATH", `${path.dirname(fake)}:${process.env.PATH}`);
        const output = command(session);
        vi.unstubAllEnvs();
        return {
          output,
          edited: JSON.parse(
            readFileSync(path.join(repo, "bin/edit.json"), "utf8"),
          ),
        };
      };

      it("remembers the files of both, so neither is reported again", () => {
        const session = start();
        write("apps/opik-frontend/src/pages/Cmd.tsx", BAD);

        const { output, edited } = editDuringCommand(session);

        expect(edited.reason).toContain("Later.tsx:1:");
        expect(output.reason).toContain("Cmd.tsx:1:");
        expect(command(session)).toBeNull();
      });

      it("tells the user only once that the checks can't run", () => {
        const session = start();
        write("apps/opik-frontend/.oxlintrc.oort.json", "{ broken");
        write("apps/opik-frontend/src/pages/Cmd.tsx", BAD);

        const { output, edited } = editDuringCommand(session);

        expect(edited.systemMessage).toContain("was not checked");
        expect(output.systemMessage).toBeUndefined();
      });
    });

    it("starts counting now when the session start was missed", () => {
      const session = randomUUID();
      write("apps/opik-frontend/src/pages/Missed.tsx", BAD);

      expect(command(session)).toBeNull();
    });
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

  it("tells the user once when the checks can't run", () => {
    const session = randomUUID();
    write("apps/opik-frontend/.oxlintrc.oort.json", "{ broken");
    const file = write("apps/opik-frontend/src/pages/A.tsx", "let a = 1;\n");

    vi.stubEnv("FORCE_COLOR", "1");
    const { status, output } = hook("after-edit", edit(session, file));
    vi.unstubAllEnvs();

    expect(status).toBe(0);
    expect(output.decision).toBeUndefined();
    expect(output.systemMessage).not.toContain("\u001b");
    expect(output.systemMessage).toContain("was not checked");
    expect(output.systemMessage).toContain("oxlint failed");
    expect(hook("after-edit", edit(session, file)).output).toBeNull();
    expect(hook("stop", { session_id: session }).output).toBeNull();
  });

  it("tells the user once when there is no main branch to compare with", () => {
    const session = randomUUID();
    git("branch", "-m", "work");
    const file = write(
      "apps/opik-frontend/src/pages/A.tsx",
      'export const A = "#123456";\n',
    );

    const { output } = hook("after-edit", edit(session, file));

    expect(output.systemMessage).toContain("was not checked");
    expect(output.systemMessage).toContain("Oort checks skipped");
    expect(hook("after-edit", edit(session, file)).output).toBeNull();
  });

  it("tells the user once when git can't say what changed", () => {
    const session = randomUUID();
    const input = { session_id: session, hook_event_name: "PostToolUse" };
    hook("session-start", input);
    write(".git/index", "broken");

    const { status, output } = hook("after-command", input);

    expect(status).toBe(0);
    expect(output.systemMessage).toContain("was not checked");
    expect(output.systemMessage).toContain("index");
    expect(hook("stop", input).output).toBeNull();
  });

  it("says at the start when it can't save its notes, and still checks edits", () => {
    const session = randomUUID();
    writeFileSync(path.join(home, ".cache"), "a file, not a folder");
    const file = write(
      "apps/opik-frontend/src/pages/A.tsx",
      'export const A = "#123456";\n',
    );
    const input = { session_id: session, hook_event_name: "PostToolUse" };

    expect(hook("session-start", input).output.systemMessage).toContain(
      "made from the terminal are not checked",
    );
    expect(hook("after-command", input)).toEqual({ status: 0, output: null });
    expect(hook("after-edit", edit(session, file)).output.reason).toContain(
      "A.tsx:1:",
    );
  });

  it("keeps its notes in the user's own folder and removes old ones", () => {
    const notes = path.join(home, ".cache/oort-claude-hooks");
    hook("session-start", { session_id: "old" });
    hook("session-start", { session_id: "recent" });
    const longAgo = Date.now() / 1000 - 31 * 24 * 60 * 60;
    utimesSync(path.join(notes, "old.json"), longAgo, longAgo);

    hook("session-start", { session_id: "new" });

    expect(readdirSync(notes).sort()).toEqual(["new.json", "recent.json"]);
    expect(statSync(notes).mode & 0o077).toBe(0);
  });

  it("runs the installed command when the checkout is reached through a symlink", () => {
    const link = path.join(home, "opik");
    symlinkSync(repo, link);
    write(
      "apps/opik-frontend/src/pages/L.tsx",
      'export const L = "#123456";\n',
    );
    const [{ command }] = addHooks({}).hooks.PostToolUse[0].hooks;

    const result = spawnSync("sh", ["-c", command], {
      encoding: "utf8",
      input: JSON.stringify(
        edit(
          randomUUID(),
          path.join(link, "apps/opik-frontend/src/pages/L.tsx"),
        ),
      ),
      env: { ...process.env, CI: "", HOME: home, CLAUDE_PROJECT_DIR: link },
    });

    expect(JSON.parse(result.stdout).reason).toContain("L.tsx:1:");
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
