import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const FRONTEND_DIR = path.resolve(import.meta.dirname, "../..");
const FIXTURES = path.join(import.meta.dirname, "fixtures");
const OXLINT = path.join(FRONTEND_DIR, "node_modules/.bin/oxlint");

type Diagnostic = {
  code: string;
  labels: { span: { line: number } }[];
};

const lint = (file: string) => {
  const result = spawnSync(
    OXLINT,
    ["-c", ".oxlintrc.oort.json", "--format", "json", file],
    {
      cwd: FRONTEND_DIR,
      encoding: "utf8",
    },
  );
  const { diagnostics } = JSON.parse(result.stdout) as {
    diagnostics: Diagnostic[];
  };
  return diagnostics
    .map(
      (d) =>
        `${d.labels[0].span.line} ${d.code.replace(/^oort\((.*)\)$/, "$1")}`,
    )
    .sort();
};

const expected = (file: string) =>
  readFileSync(file, "utf8")
    .split("\n")
    .flatMap((line, index) => {
      const marker = /expect: ([\w\s,-]+?)\s*(\*\/\})?$/.exec(line);
      return marker
        ? marker[1].split(",").map((check) => `${index + 1} ${check.trim()}`)
        : [];
    })
    .sort();

describe("oort lint rules", () => {
  it("reports every marked problem, on its line, and nothing else", () => {
    const file = path.join(FIXTURES, "bad.tsx");
    const want = expected(file);

    expect(want.length).toBeGreaterThan(20);
    expect(lint(file)).toEqual(want);
  });

  it("covers all nine checks", () => {
    const checks = new Set(
      expected(path.join(FIXTURES, "bad.tsx")).map((e) => e.split(" ")[1]),
    );

    expect([...checks].sort()).toEqual([
      "arbitrary-value",
      "browser-dialog",
      "hex-color",
      "light-slate-text",
      "outgoing-component",
      "raw-element",
      "removed-component",
      "vague-error",
      "wrong-term",
    ]);
  });

  it("lets the listed files keep their colors, and only their colors", () => {
    const { overrides } = JSON.parse(
      readFileSync(path.join(FRONTEND_DIR, ".oxlintrc.oort.json"), "utf8"),
    ) as { overrides: { files: string[]; rules: Record<string, string> }[] };

    expect(overrides.map(({ rules }) => rules)).toEqual([
      { "oort/hex-color": "off" },
    ]);
    for (const file of overrides[0].files) {
      expect(readFileSync(path.join(FRONTEND_DIR, file), "utf8")).toMatch(
        /"#[\da-f]{3,8}"/i,
      );
      expect(lint(file).filter((e) => e.endsWith("hex-color"))).toEqual([]);
    }
  });

  it("stays quiet on comments, types, comparisons, keys, placeholders and token values", () => {
    expect(lint(path.join(FIXTURES, "good.tsx"))).toEqual([]);
  });
});
