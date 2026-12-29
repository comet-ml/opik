import { readFileSync } from "node:fs";
import postcss from "postcss";
import tailwindcss, { Config } from "tailwindcss";
import { beforeAll, describe, expect, it } from "vitest";

import { cn } from "@/lib/utils";
import { DS_COLORS } from "./dsColors";

const MODES = ["light", "dark"] as const;
type Mode = (typeof MODES)[number];

const read = (path: string) =>
  readFileSync(new URL(path, import.meta.url), "utf8");
const mainScss = read("../main.scss");
const darkStart = mainScss.indexOf("\n  .dark {");

const definedIn = (scss: string) =>
  Array.from(
    scss.matchAll(/--ds-([\w-]+): (#[0-9a-f]{6});/g),
    ([, name, hex]) => ({ name, hex }),
  );

const DEFINED = {
  light: definedIn(mainScss.slice(0, darkStart)),
  dark: definedIn(mainScss.slice(darkStart)),
};

const HUES = ["cyan", "fuchsia", "lime", "pink", "teal", "violet", "yellow"];
const STATUSES = ["error", "success", "warning"];

const hexOf = (name: string, mode: Mode) =>
  DEFINED[mode].find((color) => color.name === name)?.hex ?? "";

const luminance = (hex: string) => {
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};

const contrast = (a: string, b: string) => {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
};

type Pair = [string, string, number];

const TEXT = 4.5;
const GRAPHIC = 3;

const pairs = (fgs: string[], bgs: string[], min: number) =>
  fgs.flatMap((fg) => bgs.map((bg): Pair => [fg, bg, min]));

const SURFACES = [
  "background-primary",
  "background-primary-hover",
  "background-primary-active",
  "background-secondary",
  "background-subtle",
];
const ACTIONS = [
  "action-primary",
  "action-primary-hover",
  "action-primary-active",
];
const SERIES = [1, 2, 3, 4, 5, 6, 7].map((i) => `chart-series-${i}`);
const ACCENT_MARKS = HUES.map((h) => `accent-${h}-mark`);

const CONTRAST_PAIRS: Pair[] = [
  ...pairs(
    [
      "text-primary",
      "text-secondary",
      "text-placeholder",
      "text-brand",
      ...STATUSES.map((s) => `status-${s}-text`),
    ],
    SURFACES,
    TEXT,
  ),
  ...pairs(["text-on-action"], ACTIONS, TEXT),
  ...pairs(["icon-on-action"], ACTIONS, GRAPHIC),
  ...pairs(["icon-primary", "icon-secondary", "icon-brand"], SURFACES, GRAPHIC),
  ...pairs(
    ["icon-primary-hover", "icon-secondary-hover"],
    ["background-primary-hover"],
    GRAPHIC,
  ),
  ...pairs(
    ["icon-primary-active", "icon-secondary-active"],
    ["background-primary-active"],
    GRAPHIC,
  ),
  ...pairs(
    ["icon-on-color"],
    [
      ...STATUSES.map((s) => `status-${s}-tile`),
      ...HUES.map((h) => `accent-${h}-tile`),
    ],
    GRAPHIC,
  ),
  ...pairs(
    [
      "border-focus",
      "border-strong",
      ...STATUSES.flatMap((s) => [
        `status-${s}-default`,
        `status-${s}-mark`,
        `chart-${s}`,
      ]),
      ...ACCENT_MARKS,
      ...SERIES,
    ],
    ["background-primary"],
    GRAPHIC,
  ),
];

// Pairs that miss design's contrast rule in the Figma values read on
// 23 Dec 2026. They are findings for design, so the values stay as designed;
// when Figma fixes one, remove it here.
const KNOWN_CONTRAST_GAPS = [
  "light text-secondary on background-primary-active",
  "light text-secondary on background-secondary",
  "light text-placeholder on background-primary-active",
  "light text-placeholder on background-secondary",
  "light status-error-text on background-primary-active",
  "light status-error-text on background-secondary",
  "light status-success-text on background-primary-active",
  "light status-success-text on background-secondary",
  "dark status-error-text on background-primary-active",
  "dark status-error-text on background-secondary",
  "dark text-on-action on action-primary-hover",
  ...[
    "status-success-default",
    "status-success-mark",
    "status-warning-default",
    "status-warning-mark",
    "chart-success",
    "chart-warning",
    ...ACCENT_MARKS,
    ...SERIES,
  ].map((name) => `light ${name} on background-primary`),
];

const failingPairs = () =>
  MODES.flatMap((mode) =>
    CONTRAST_PAIRS.filter(
      ([fg, bg, min]) => contrast(hexOf(fg, mode), hexOf(bg, mode)) < min,
    ).map(([fg, bg]) => `${mode} ${fg} on ${bg}`),
  );

describe("DS 2.0 colors in main.scss", () => {
  it("defines the colors the Tailwind config uses, once in light and once in dark", () => {
    const used = new Set(
      Array.from(
        JSON.stringify(DS_COLORS).matchAll(/var\(--ds-([\w-]+)\)/g),
        ([, name]) => name,
      ),
    );
    MODES.forEach((mode) => {
      expect(DEFINED[mode].map(({ name }) => name).sort(), mode).toEqual(
        [...used].sort(),
      );
    });
    expect(mainScss.match(/--ds-[\w-]+:/g)).toHaveLength(
      used.size * MODES.length,
    );
  });

  it("meets design's contrast rule, apart from the known gaps", () => {
    expect(failingPairs().sort()).toEqual([...KNOWN_CONTRAST_GAPS].sort());
  });
});

// A variable path keeps tsc from pulling the untyped Tailwind config into the
// src project, which it has never type-checked.
const TAILWIND_CONFIG = "../../tailwind.config";

const CLASS_TO_VARIABLE = {
  "bg-ds-primary": "background-primary",
  "bg-ds-secondary-hover": "background-secondary-hover",
  "bg-ds-action-primary": "action-primary",
  "bg-ds-border-default": "border-default",
  "bg-ds-status-error": "status-error-default",
  "bg-ds-status-error-tile": "status-error-tile",
  "bg-ds-accent-lime-tile": "accent-lime-tile",
  "text-ds-primary": "text-primary",
  "text-ds-on-action": "text-on-action",
  "text-ds-status-error": "status-error-text",
  "text-ds-icon-primary": "icon-primary",
  "text-ds-accent-lime-mark": "accent-lime-mark",
  "border-ds-default": "border-default",
  "border-ds-status-error": "status-error-default",
  "divide-ds-default": "border-default",
  "ring-ds-focus": "border-focus",
  "ring-offset-ds-background-primary": "background-primary",
  "outline-ds-focus": "border-focus",
  "fill-ds-icon-on-color": "icon-on-color",
  "stroke-ds-chart-series-1": "chart-series-1",
};

describe("DS 2.0 classes", () => {
  let config: Config;

  const compile = async (classes: string[]) => {
    const content = [{ raw: classes.join(" "), extension: "html" }];
    const { root } = await postcss([
      tailwindcss({ ...config, content }),
    ]).process("@tailwind utilities;", { from: undefined });
    const compiled: Record<string, string> = {};
    root.walkRules((rule) => {
      const [, className] = rule.selector.match(/^\.([\w\\/-]+)/) ?? [];
      if (className) compiled[className.replaceAll("\\", "")] = rule.toString();
    });
    return compiled;
  };

  beforeAll(async () => {
    config = (await import(/* @vite-ignore */ TAILWIND_CONFIG)).default;
  });

  it("use the variable they are named after", async () => {
    const compiled = await compile(Object.keys(CLASS_TO_VARIABLE));
    Object.entries(CLASS_TO_VARIABLE).forEach(([className, variable]) => {
      expect(compiled[className], className).toContain(`var(--ds-${variable})`);
    });
  });

  it("exist only for the utilities a color is meant for", async () => {
    expect(
      await compile([
        "bg-ds-placeholder",
        "text-ds-subtle",
        "text-ds-status-error-tile",
        "border-ds-chart-series-1",
      ]),
    ).toEqual({});
  });

  it("can be made transparent", async () => {
    const compiled = await compile(["bg-ds-primary/50"]);
    expect(compiled["bg-ds-primary/50"]).toContain(
      "var(--ds-background-primary) calc(0.5 * 100%)",
    );
  });

  it("leave today's classes as they were", async () => {
    const compiled = await compile(["bg-primary", "text-secondary"]);
    expect(compiled["bg-primary"]).toContain("var(--primary)");
    expect(compiled["text-secondary"]).toContain("var(--secondary)");
  });

  it("replace a color but keep a text size in cn()", () => {
    expect(cn("text-sm", "text-ds-secondary")).toBe(
      "text-sm text-ds-secondary",
    );
    expect(cn("text-muted-slate", "text-ds-secondary")).toBe(
      "text-ds-secondary",
    );
    expect(cn("border", "border-ds-default")).toBe("border border-ds-default");
  });
});
