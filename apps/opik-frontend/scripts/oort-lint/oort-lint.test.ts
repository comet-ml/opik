import { execFileSync, spawnSync } from "node:child_process";
import {
  chmodSync,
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
  definesComponent,
  dropMoved,
  inScope,
  duplicateSeverity,
  importsFile,
  isIgnored,
  keepAdded,
  parseDiff,
  styleProblems,
  wasCutOut,
} from "./oort-lint.mjs";

const FRONTEND_DIR = path.resolve(import.meta.dirname, "../..");

describe("parseDiff", () => {
  it("collects the added line numbers and the removed lines from a -U0 diff", () => {
    const diff = [
      "diff --git a/src/a.tsx b/src/a.tsx",
      "--- a/src/a.tsx",
      "+++ b/src/a.tsx",
      "@@ -3,0 +4,2 @@ export const A",
      "+one",
      "+two",
      "@@ -10 +12 @@",
      "-old",
      "+new",
      "@@ -20,2 +21,0 @@",
      "-gone",
      "-gone",
      "diff --git a/src/b.tsx b/src/b.tsx",
      "--- a/src/b.tsx",
      "+++ /dev/null",
      "@@ -1 +0,0 @@",
      "-deleted",
    ].join("\n");

    const { added, removed } = parseDiff(diff);

    expect([...added.keys()]).toEqual(["src/a.tsx"]);
    expect([...added.get("src/a.tsx")]).toEqual([4, 5, 12]);
    expect(removed).toEqual([
      { file: "src/a.tsx", lines: [] },
      { file: "src/a.tsx", lines: ["old"] },
      { file: "src/a.tsx", lines: ["gone", "gone"] },
      { file: null, lines: ["deleted"] },
    ]);
  });

  it("reads a path with a space, and code that looks like a file header", () => {
    const diff = [
      "+++ b/src/a b.tsx\t",
      "@@ -1 +1,2 @@",
      "--- total;",
      "\\ No newline at end of file",
      "+next",
      "+++ total;",
      "@@ -9,0 +11 @@",
      "+last",
    ].join("\n");

    const { added, removed } = parseDiff(diff);

    expect([...added.keys()]).toEqual(["src/a b.tsx"]);
    expect([...added.get("src/a b.tsx")]).toEqual([1, 2, 11]);
    expect(removed.map((r: { lines: string[] }) => r.lines)).toEqual([
      ["-- total;"],
      [],
    ]);
  });
});

describe("keepAdded", () => {
  it("keeps only problems on added lines", () => {
    const problems = [
      { file: "src/a.tsx", line: 4 },
      { file: "src/a.tsx", line: 6 },
      { file: "src/b.tsx", line: 4 },
    ];

    expect(
      keepAdded(problems, new Map([["src/a.tsx", new Set([4, 5])]])),
    ).toEqual([{ file: "src/a.tsx", line: 4 }]);
  });
});

describe("dropMoved", () => {
  const BUTTON = [
    "<button",
    'type="button"',
    'className="flex items-center gap-1 text-primary"',
    ">",
  ];
  const kept = (removed: string[][], text: string[], addedLines?: number[]) =>
    dropMoved(
      text.flatMap((raw, i) =>
        raw.trim() === "<button" ? [{ file: "a", line: i + 1 }] : [],
      ),
      {
        added: new Map([
          ["a", new Set(addedLines ?? text.map((_, i) => i + 1))],
        ]),
        removed: removed.map((lines) => ({ file: "b", lines })),
      },
      () => text.join("\n"),
    ).map(({ line }: { line: number }) => line);

  it.each([
    ["moved", [BUTTON], BUTTON, []],
    ["moved and indented", [BUTTON], BUTTON.map((l) => `    ${l}`), []],
    ["moved with new code around it", [BUTTON], ["a", ...BUTTON, "b"], []],
    ["not deleted anywhere", [["other"]], BUTTON, [1]],
    [
      "too short to tell from other code",
      [["onClick,", "}) => (", ...BUTTON.slice(0, 2), "x"]],
      ["onClick,", "}) => (", ...BUTTON.slice(0, 2), "y"],
      [3],
    ],
    [
      "moved with the lines above it",
      [
        [
          '<div className="flex items-center justify-between gap-2">',
          "<button",
        ],
      ],
      ['<div className="flex items-center justify-between gap-2">', "<button"],
      [],
    ],
    ["moved once and pasted twice", [BUTTON], [...BUTTON, ...BUTTON], [5]],
    ["moved twice", [BUTTON, BUTTON], [...BUTTON, ...BUTTON], []],
  ])("code %s", (_, removed, text, want) => {
    expect(kept(removed, text)).toEqual(want);
  });

  it("doesn't count lines that were there before as part of the move", () => {
    expect(kept([BUTTON], BUTTON, [1, 2])).toEqual([1]);
  });

  it("excuses every problem on a moved line", () => {
    const line = 'className="w-[312px] text-light-slate placeholder:italic"';
    const problems = [
      { file: "a", line: 1, check: "arbitrary-value" },
      { file: "a", line: 1, check: "light-slate-text" },
    ];

    expect(
      dropMoved(
        problems,
        {
          added: new Map([["a", new Set([1])]]),
          removed: [{ file: "b", lines: [line] }],
        },
        () => line,
      ),
    ).toEqual([]);
  });
});

describe("definesComponent", () => {
  it.each([
    ["const RunBadge = () => {", true],
    ["export const RunBadge: React.FC<Props> = ({ run }) => (", true],
    ["export default function RunBadge() {", true],
    ["<RunBadge run={run} />", false],
    ["const RunBadgeList = () => {", false],
    ["const OldRunBadge = () => {", false],
  ])("%s defines RunBadge: %s", (text, want) => {
    expect(definesComponent(text, "RunBadge")).toBe(want);
  });
});

describe("wasCutOut", () => {
  const PAGE = "src/v2/pages/Runs/RunsPage.tsx";
  const CHIP = "src/v2/pages/Runs/Chip.tsx";
  const GONE = [{ file: PAGE, lines: ["const Chip = ({ a }) => <b>{a}</b>;"] }];
  const cutOut = (page: string, removed: object[] = GONE) =>
    wasCutOut(CHIP, removed, () => page);

  it.each([
    ["now imports it", 'import Chip from "./Chip";', true],
    ["imports it by alias", 'import Chip from "@/v2/pages/Runs/Chip";', true],
    ["doesn't import it", 'import { Tag } from "@/ui/tag";', false],
    ["imports another Chip", 'import Chip from "@/shared/Chip/Chip";', false],
  ])("a page that lost its own Chip and %s: %s", (_, page, want) => {
    expect(cutOut(page)).toBe(want);
  });

  it("is false when the page never had the component, or is deleted", () => {
    const page = 'import Chip from "./Chip";';

    expect(cutOut(page, [{ file: PAGE, lines: ["<Tag />"] }])).toBe(false);
    expect(cutOut(page, [{ ...GONE[0], file: null }])).toBe(false);
  });

  it("follows a relative import out of the page's folder", () => {
    expect(importsFile(PAGE, 'import C from "../Home/Chip";', CHIP)).toBe(
      false,
    );
    expect(
      importsFile(
        PAGE,
        'import C from "../Home/Chip";',
        "src/v2/pages/Home/Chip.tsx",
      ),
    ).toBe(true);
  });
});

describe("scope", () => {
  it.each([
    ["src/v2/pages/Page.tsx", true],
    ["src/main.scss", true],
    ["src/ui/button.tsx", false],
    ["src/lib/date.test.ts", false],
    ["src/shared/Tag/Tag.stories.tsx", false],
    ["src/lib/__tests__/x.ts", false],
    ["scripts/oort-lint/plugin.mjs", false],
  ])("%s in scope: %s", (file, want) => {
    expect(inScope(file)).toBe(want);
  });

  it.each([
    ["src/v2/pages/Rules/RuleStatusBadge.tsx", "error"],
    ["src/shared/ExperimentTag/ExperimentTag.tsx", "error"],
    ["src/v2/pages/Topics/TopicMetaChip.tsx", "error"],
    ["src/v2/pages/Runs/TrainingRunStatusPill.tsx", "error"],
    ["src/v2/pages/Home/StatCard.tsx", "warning"],
    ["src/shared/CopyButton/CopyButton.tsx", "warning"],
    ["src/v2/pages/Rules/AddRuleDialog.tsx", "warning"],
    ["src/ui/badge.tsx", null],
    ["src/ui/StatusBadge.tsx", null],
    ["src/v2/pages/Rules/RuleStatusBadge.test.tsx", null],
    ["src/v2/pages/Rules/badgeColors.ts", null],
    ["src/v2/pages/Rules/Tags.tsx", null],
    ["src/v2/pages/Home/StatCard.ts", null],
    ["src/v2/pages/Rules/useAddTag.ts", null],
    ["src/v2/pages/Layout/useLayoutDialog.ts", null],
  ])("a new %s is a duplicate %s", (file, want) => {
    expect(duplicateSeverity(file, 'import React from "react";')).toBe(want);
  });

  it.each([
    ["src/v2/pages/Runs/ModelReadyTag.tsx", "@/ui/tag", null],
    ["src/v2/pages/Runs/CostStatChip.tsx", "./StatChip", null],
    [
      "src/v2/pages/Runs/RunStatusPill.tsx",
      "@/shared/StatusDotPill/StatusDotPill",
      null,
    ],
    ["src/v2/pages/Runs/DeleteRunDialog.tsx", "@/ui/dialog", null],
    ["src/v2/pages/Runs/NoPriceChip.tsx", "@/ui/button", "error"],
    ["src/v2/pages/Runs/NoPriceChip.tsx", "lucide-react", "error"],
    ["src/v2/pages/Runs/PinButton.tsx", "@/ui/tag", "warning"],
  ])("a new %s that imports %s is a duplicate %s", (file, source, want) => {
    const text = `import React from "react";\nimport {\n  X,\n} from "${source}";`;
    expect(duplicateSeverity(file, text)).toBe(want);
  });
});

describe("isIgnored", () => {
  const problem = { file: "src/a.tsx", line: 2, check: "hex-color" };

  it.each([
    ["on the line above", "// oort-ignore hex-color: brand logo\nx", true],
    ["on the same line", "a\nx // oort-ignore hex-color: brand logo", true],
    ["in JSX", "{/* oort-ignore hex-color: brand logo */}\nx", true],
    ["for another check", "// oort-ignore raw-element: brand logo\nx", false],
    ["without a reason", "// oort-ignore hex-color:\nx", false],
    ["without a reason in JSX", "{/* oort-ignore hex-color: */}\nx", false],
    ["on the line below", "a\nx\n// oort-ignore hex-color: logo", false],
    ["after code on the line above", "a // oort-ignore hex-color: b\nx", false],
    [
      "in JSX before code above",
      "{/* oort-ignore hex-color: b */} a\nx",
      false,
    ],
    ["indented above", "  /* oort-ignore hex-color: logo */\n  x", true],
  ])("a comment %s: %s", (_, text, want) => {
    expect(isIgnored(problem, text)).toBe(want);
  });
});

describe("styleProblems", () => {
  it("checks hex colors and one-off values, but not token definitions or comments", () => {
    const text = [
      ":root {",
      "  --chart-blue: #5155f5;",
      "}",
      ".a {",
      "  color: #fff; /* was #000 */",
      "  @apply p-[3px];",
      "  // #123456 in a comment",
      "  @apply placeholder:text-light-slate;",
      "  @apply bg-[#89deff];",
      "}",
    ].join("\n");

    expect(
      styleProblems("src/x.scss", text).map(
        (p: { line: number; check: string }) => `${p.line} ${p.check}`,
      ),
    ).toEqual([
      "5 hex-color",
      "6 arbitrary-value",
      "8 light-slate-text",
      "9 hex-color",
    ]);
  });
});

type Problem = {
  file: string;
  line: number;
  check: string;
  severity: string;
};

const COMMITTER = [
  "user.name=t",
  "user.email=t@t",
  "commit.gpgsign=false",
].flatMap((setting) => ["-c", setting]);

const createRepo = () => {
  const repo = mkdtempSync(path.join(os.tmpdir(), "oort-lint-"));
  const git = (...args: string[]) =>
    execFileSync("git", [...COMMITTER, ...args], {
      cwd: repo,
      encoding: "utf8",
    }).trim();
  const write = (file: string, text: string) => {
    const full = path.join(repo, file);
    mkdirSync(path.dirname(full), { recursive: true });
    writeFileSync(full, text);
  };
  const commit = (message: string) => {
    git("add", "-A");
    git("commit", "-q", "--no-verify", "-m", message);
    return git("rev-parse", "HEAD");
  };
  const run = (args: string[], env: Record<string, string> = {}, cwd = repo) =>
    spawnSync(
      "node",
      [
        path.join(cwd, "apps/opik-frontend/scripts/oort-lint/oort-lint.mjs"),
        ...args,
      ],
      {
        cwd,
        encoding: "utf8",
        env: {
          ...process.env,
          CI: "",
          OORT_LINT_BASE: "",
          GITHUB_ACTIONS: "",
          ...env,
        },
      },
    );
  const parse = (json: string) =>
    (JSON.parse(json) as Problem[]).map(
      (p) =>
        `${p.file.replace("apps/opik-frontend/", "")}:${p.line} ${p.check}${p.severity === "warning" ? " (warning)" : ""}`,
    );
  const problems = (args: string[], cwd = repo) => {
    const result = run([...args, "--json"], {}, cwd);
    return { status: result.status, found: parse(result.stdout) };
  };

  const frontend = path.join(repo, "apps/opik-frontend");
  mkdirSync(path.join(frontend, "scripts/oort-lint"), { recursive: true });
  for (const file of [
    "scripts/oort-lint/plugin.mjs",
    "scripts/oort-lint/oort-lint.mjs",
    ".oxlintrc.oort.json",
  ]) {
    cpSync(path.join(FRONTEND_DIR, file), path.join(frontend, file));
  }
  symlinkSync(
    realpathSync(path.join(FRONTEND_DIR, "node_modules")),
    path.join(frontend, "node_modules"),
  );
  write(".gitignore", "node_modules\n");
  git("init", "-q", "-b", "trunk");

  return {
    repo,
    git,
    write,
    commit,
    run,
    parse,
    problems,
    cleanup: () => rmSync(repo, { recursive: true, force: true }),
  };
};

describe("oort-lint.mjs on a git repository", () => {
  let r: ReturnType<typeof createRepo>;

  beforeAll(() => {
    r = createRepo();
    r.write(
      "apps/opik-frontend/src/pages/Old.tsx",
      'export const A = () => <div className="text-light-slate">a</div>;\n',
    );
    r.write(
      "apps/opik-frontend/src/pages/Moved.tsx",
      'export const M = () => <div className="bg-[#abcdef]">m</div>;\n',
    );
    r.write(
      "apps/opik-frontend/src/pages/old.scss",
      ".a {\n  color: #000;\n}\n",
    );
    r.commit("base");

    r.write(
      "apps/opik-frontend/src/pages/Old.tsx",
      'export const A = () => <div className="text-light-slate">a</div>;\nexport const B = () => <div style={{ color: "#fff" }}>b</div>;\n',
    );
    r.write(
      "apps/opik-frontend/src/pages/StatusBadge.tsx",
      "export const StatusBadge = () => <button>ok</button>;\n",
    );
    r.write(
      "apps/opik-frontend/src/pages/EditDialog.tsx",
      "export const EditDialog = () => null;\n",
    );
    r.write(
      "apps/opik-frontend/src/pages/old.scss",
      ".a {\n  color: #000;\n  --token: #fff;\n  background: #123456;\n}\n",
    );
    r.write(
      "apps/opik-frontend/src/ui/thing.tsx",
      'export const T = () => <button className="text-light-slate" />;\n',
    );
    r.write(
      "apps/opik-frontend/src/pages/Old.test.tsx",
      'export const t = "#fff";\n',
    );
    mkdirSync(path.join(r.repo, "apps/opik-frontend/src/other"));
    r.git(
      "mv",
      "apps/opik-frontend/src/pages/Moved.tsx",
      "apps/opik-frontend/src/other/MovedDialog.tsx",
    );
  });

  afterAll(() => r.cleanup());

  const ADDED_IN_PAGES = [
    "src/pages/EditDialog.tsx:1 duplicate-component (warning)",
    "src/pages/Old.tsx:2 hex-color",
    "src/pages/StatusBadge.tsx:1 duplicate-component",
    "src/pages/StatusBadge.tsx:1 raw-element",
    "src/pages/old.scss:4 hex-color",
  ];

  it("reports only added lines, new duplicates and styles, and skips moves, src/ui and tests", () => {
    const { status, found } = r.problems(["--base", "HEAD"]);

    expect(status).toBe(1);
    expect(found.sort()).toEqual(ADDED_IN_PAGES);
  });

  it("limits the check to the files it is given", () => {
    const { found } = r.problems([
      "--base",
      "HEAD",
      "apps/opik-frontend/src/pages/Old.tsx",
    ]);

    expect(found).toEqual(["src/pages/Old.tsx:2 hex-color"]);
  });

  it("checks the files of a folder it is given, untracked ones too", () => {
    const { found } = r.problems([
      "--base",
      "HEAD",
      "apps/opik-frontend/src/pages",
    ]);

    expect(found.sort()).toEqual(ADDED_IN_PAGES);
  });

  it("reports every line with --all-lines", () => {
    const { found } = r.problems([
      "--all-lines",
      "apps/opik-frontend/src/pages/Old.tsx",
    ]);

    expect(found).toEqual([
      "src/pages/Old.tsx:1 light-slate-text",
      "src/pages/Old.tsx:2 hex-color",
    ]);
  });

  it("reports every line of a folder with --all-lines", () => {
    const { found } = r.problems([
      "--all-lines",
      "apps/opik-frontend/src/pages",
    ]);

    expect(found.sort()).toEqual([
      "src/pages/Old.tsx:1 light-slate-text",
      "src/pages/Old.tsx:2 hex-color",
      "src/pages/StatusBadge.tsx:1 raw-element",
      "src/pages/old.scss:2 hex-color",
      "src/pages/old.scss:4 hex-color",
    ]);
  });

  it("fails on an argument that is neither a file nor a folder", () => {
    const result = r.run(["--all-lines", "apps/opik-frontend/src/nope"]);

    expect(result.status).toBe(2);
    expect(result.stderr).toContain(
      "Not a file or folder: apps/opik-frontend/src/nope",
    );
  });

  it("passes when the change adds no problems", () => {
    const result = r.run([
      "--base",
      "HEAD",
      "apps/opik-frontend/src/other/MovedDialog.tsx",
    ]);

    expect(result.status).toBe(0);
    expect(result.stdout).toContain("no problems");
  });

  it("passes with only warnings, and prints them", () => {
    const result = r.run([
      "--base",
      "HEAD",
      "apps/opik-frontend/src/pages/EditDialog.tsx",
    ]);

    expect(result.status).toBe(0);
    expect(result.stdout).toContain("duplicate-component (warning)");
  });

  it("passes a problem kept on purpose, and says how many", () => {
    const file = "apps/opik-frontend/src/kept/Logo.tsx";
    r.write(
      file,
      '// oort-ignore hex-color: the partner brand color\nexport const LOGO = "#ff0000";\n',
    );

    const result = r.run(["--base", "HEAD", file]);

    expect(result.status).toBe(0);
    expect(result.stdout).toContain("Kept on purpose with oort-ignore: 1.");
  });

  it("names the file and line it can't read", () => {
    const file = "apps/opik-frontend/src/broken/Broken.tsx";
    r.write(file, "\nexport const A = () => <div;\n");

    const result = r.run(["--base", "HEAD", file]);
    rmSync(path.join(r.repo, file));

    expect(result.status).toBe(2);
    expect(result.stderr).toContain("Cannot read src/broken/Broken.tsx:2:");
  });

  it("skips in CI when no base ref is given", () => {
    const result = r.run([], { CI: "true" });

    expect(result.status).toBe(0);
    expect(result.stdout).toContain("skipped");
  });

  it("annotates problems in GitHub Actions", () => {
    const result = r.run(
      ["--base", "HEAD", "apps/opik-frontend/src/pages/Old.tsx"],
      { GITHUB_ACTIONS: "true" },
    );

    expect(result.stdout).toContain(
      "::error file=apps/opik-frontend/src/pages/Old.tsx,line=2,col=",
    );
  });
});

describe("code that was only moved", () => {
  const PAGES = "apps/opik-frontend/src/pages";
  const BADGE =
    '  <span className="w-[312px] rounded-full text-light-slate">{run.status}</span>\n';
  const PANEL =
    'export const Panel = () => <div className="h-[77px] text-light-slate">panel</div>;\n';
  let r: ReturnType<typeof createRepo>;

  beforeAll(() => {
    r = createRepo();
    r.write(
      `${PAGES}/Runs.tsx`,
      `const RunBadge = ({ run }) => (\n${BADGE});\n\nexport const Runs = ({ run }) => <RunBadge run={run} />;\n`,
    );
    r.write(`${PAGES}/Panel.tsx`, PANEL);
    r.commit("base");
    r.write(
      `${PAGES}/Runs.tsx`,
      'import RunBadge from "./RunBadge";\n\nexport const Runs = ({ run }) => <RunBadge run={run} />;\n',
    );
    r.write(
      `${PAGES}/RunBadge.tsx`,
      `const RunBadge = ({ run }) => (\n${BADGE});\n\nexport default RunBadge;\n`,
    );
    rmSync(path.join(r.repo, `${PAGES}/Panel.tsx`));
    r.write(
      `${PAGES}/BigPanel.tsx`,
      `${Array.from({ length: 9 }, (_, i) => `export const n${i} = ${i};`).join("\n")}\n${PANEL}`,
    );
  });

  afterAll(() => r.cleanup());

  it("passes before the new files are added to git, and after", () => {
    expect(r.problems(["--base", "HEAD"])).toEqual({ status: 0, found: [] });

    r.git("add", "-A");

    expect(r.problems(["--base", "HEAD"])).toEqual({ status: 0, found: [] });
  });

  it("reports a new component that only shares its name with a deleted one", () => {
    const file = `${PAGES}/other/RunBadge.tsx`;
    r.write(file, "export const RunBadge = () => <b>new</b>;\n");

    expect(r.problems(["--base", "HEAD", file]).found).toEqual([
      "src/pages/other/RunBadge.tsx:1 duplicate-component",
    ]);
  });

  it("still reports what is new in a file with moved code", () => {
    const file = `${PAGES}/BigPanel.tsx`;
    r.write(file, `${PANEL}export const color = "#123456";\n`);

    expect(r.problems(["--base", "HEAD", file]).found).toEqual([
      "src/pages/BigPanel.tsx:2 hex-color",
    ]);
  });
});

describe("a developer's own git settings", () => {
  const PAGES = "apps/opik-frontend/src/pages";
  const OLD = 'export const old = "text-light-slate";\n';
  let r: ReturnType<typeof createRepo>;

  beforeAll(() => {
    r = createRepo();
    r.write(`${PAGES}/Between.tsx`, `\n${OLD}\n`);
    r.write(`${PAGES}/Moved.tsx`, OLD);
    r.commit("base");
    r.write(`${PAGES}/Between.tsx`, `// new\n\n${OLD}\n// new\n`);
    r.write(`${PAGES}/Größe.tsx`, 'export const g = "text-light-slate";\n');
    r.write(
      `${PAGES}/With Space.tsx`,
      'export const s = "text-light-slate";\n',
    );
    r.git("mv", `${PAGES}/Moved.tsx`, `${PAGES}/Renamed.tsx`);
    r.git("add", "-A");
  });

  afterAll(() => r.cleanup());

  it.each([
    ["core.quotePath", "true"],
    ["diff.mnemonicPrefix", "true"],
    ["diff.noprefix", "true"],
    ["diff.dstPrefix", "new/"],
    ["diff.renames", "false"],
    ["diff.interHunkContext", "50"],
    ["color.ui", "always"],
  ])("%s=%s changes nothing", (key, value) => {
    const { stdout } = r.run(["--base", "HEAD", "--json"], {
      GIT_CONFIG_COUNT: "1",
      GIT_CONFIG_KEY_0: key,
      GIT_CONFIG_VALUE_0: value,
    });

    const found = (JSON.parse(stdout) as Problem[]).map(
      (p) => `${path.basename(p.file).normalize()}:${p.line} ${p.check}`,
    );
    expect(found.sort()).toEqual([
      "Größe.tsx:1 light-slate-text",
      "With Space.tsx:1 light-slate-text",
    ]);
  });

  it("stops when it can't match a path, instead of finding nothing", () => {
    const odd = `${PAGES}/we"ird.tsx`;
    r.write(odd, 'export const w = "text-light-slate";\n');
    r.git("add", "-A");

    const { status, stderr } = r.run(["--base", "HEAD"]);
    r.git("rm", "-qf", odd);

    expect(status).toBe(2);
    expect(stderr).toContain("Cannot match a path");
  });
});

describe("a git commit that runs the checks as a hook", () => {
  const FILE = "apps/opik-frontend/src/pages/Old.tsx";
  const OLD = 'export const old = "text-light-slate";\n';
  let r: ReturnType<typeof createRepo>;
  let folders: Record<string, string>;

  beforeAll(() => {
    r = createRepo();
    r.write(FILE, OLD);
    r.commit("base");
    const worktree = `${r.repo}-worktree`;
    r.git("worktree", "add", "-q", worktree);
    symlinkSync(
      realpathSync(path.join(FRONTEND_DIR, "node_modules")),
      path.join(worktree, "apps/opik-frontend/node_modules"),
    );
    const hook = ".git/hooks/pre-commit";
    r.write(
      hook,
      "#!/bin/sh\nexec node apps/opik-frontend/scripts/oort-lint/oort-lint.mjs --base HEAD --json\n",
    );
    chmodSync(path.join(r.repo, hook), 0o755);
    folders = { "a normal checkout": r.repo, "a worktree": worktree };
  });

  afterAll(() => {
    rmSync(folders["a worktree"], { recursive: true, force: true });
    r.cleanup();
  });

  const commitWith = (
    folder: string,
    added: string,
    options: string[] = [],
    args: string[] = [],
  ) => {
    const cwd = folders[folder];
    writeFileSync(path.join(cwd, FILE), OLD + added);
    execFileSync("git", ["add", FILE], { cwd });
    const { status, stderr: hookOutput } = spawnSync(
      "git",
      [
        ...COMMITTER,
        "-c",
        `core.hooksPath=${path.join(r.repo, ".git/hooks")}`,
        ...options,
        "commit",
        "-q",
        "-m",
        "change",
        ...args,
      ],
      { cwd, encoding: "utf8" },
    );
    return { status, found: r.parse(hookOutput) };
  };

  describe.each(["a normal checkout", "a worktree"])("in %s", (folder) => {
    it.each([
      ["git commit", [], []],
      ["git commit -a", [], ["-a"]],
      ["git commit <path>", [], [FILE]],
      ["git --work-tree=. commit", ["--work-tree=."], []],
    ])("%s reports only the added line", (_, options, args) => {
      const added = 'export const color = "#123456";\n';

      expect(commitWith(folder, added, options, args)).toEqual({
        status: 1,
        found: ["src/pages/Old.tsx:2 hex-color"],
      });
    });

    it("passes when only the old lines have problems", () => {
      expect(commitWith(folder, "export const fine = 1;\n")).toEqual({
        status: 0,
        found: [],
      });
    });
  });
});

describe("the base the added lines are measured from", () => {
  const PAGE = "apps/opik-frontend/src/pages/Page.tsx";
  const page = (...colors: string[]) =>
    colors.map((color, i) => `export const C${i} = "${color}";`).join("\n") +
    "\n";
  let r: ReturnType<typeof createRepo>;
  let shallow: string;

  beforeAll(() => {
    r = createRepo();
    r.write(PAGE, page("ok"));
    const forkPoint = r.commit("main");
    r.git("update-ref", "refs/remotes/origin/main", forkPoint);

    r.write(PAGE, page("ok", "#111111"));
    const upstreamMain = r.commit("main moves on upstream");
    r.git("update-ref", "refs/remotes/upstream/main", upstreamMain);

    r.git("checkout", "-q", "-b", "pr", upstreamMain);
    r.write(PAGE, page("ok", "#111111", "#222222"));
    r.commit("the PR");

    r.git("checkout", "-q", "-b", "main-later", upstreamMain);
    r.write(PAGE, page("#333333", "#111111"));
    r.commit("main moves on again");
    r.git("merge", "-q", "--no-edit", "--no-ff", "pr");
    r.git("branch", "-q", "merge-ref");
    r.git("checkout", "-q", "pr");

    shallow = mkdtempSync(path.join(os.tmpdir(), "oort-lint-shallow-"));
    rmSync(shallow, { recursive: true });
    execFileSync("git", [
      "clone",
      "-q",
      "--depth",
      "2",
      "--branch",
      "merge-ref",
      `file://${r.repo}`,
      shallow,
    ]);
    symlinkSync(
      realpathSync(path.join(FRONTEND_DIR, "node_modules")),
      path.join(shallow, "apps/opik-frontend/node_modules"),
    );
  });

  afterAll(() => {
    r.cleanup();
    rmSync(shallow, { recursive: true, force: true });
  });

  it("uses the newer of origin/main and upstream/main, so a stale fork main adds nothing", () => {
    const { found } = r.problems([]);

    expect(found).toEqual(["src/pages/Page.tsx:3 hex-color"]);
  });

  it("while main is being merged in, leaves out the lines that come from main", () => {
    const m = createRepo();
    const OTHER = "apps/opik-frontend/src/pages/Other.tsx";
    try {
      m.write(PAGE, page("ok"));
      m.git("update-ref", "refs/remotes/origin/main", m.commit("main"));
      m.git("checkout", "-q", "-b", "feature");
      m.write(PAGE, page("mine"));
      m.commit("feature");
      m.git("checkout", "-q", "trunk");
      m.write(PAGE, page("theirs"));
      m.write(OTHER, page("#555555"));
      m.git("update-ref", "refs/remotes/origin/main", m.commit("main moves"));
      m.git("checkout", "-q", "feature");
      expect(() => m.git("merge", "-q", "origin/main")).toThrow();
      m.write(PAGE, page("mine", "#666666"));
      m.git("add", "-A");

      expect(m.problems([]).found).toEqual(["src/pages/Page.tsx:2 hex-color"]);
    } finally {
      m.cleanup();
    }
  });

  it("warns and passes when there is no main to compare with", () => {
    const lone = createRepo();
    try {
      lone.write(PAGE, page("#444444"));
      lone.commit("only commit");

      const result = lone.run([]);

      expect(result.status).toBe(0);
      expect(result.stdout).toContain("skipped");
      expect(result.stdout).toContain("--base");

      const json = lone.run(["--json"]);

      expect(JSON.parse(json.stdout)).toEqual([]);
      expect(json.stderr).toContain("skipped");
    } finally {
      lone.cleanup();
    }
  });

  it("in a CI checkout of the merge, measures from the first parent", () => {
    const { found } = r.problems(["--base", "HEAD^1"], shallow);

    expect(found).toEqual(["src/pages/Page.tsx:3 hex-color"]);
  });
});
