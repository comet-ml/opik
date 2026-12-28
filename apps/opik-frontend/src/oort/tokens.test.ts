import { readFileSync } from "node:fs";
import postcss from "postcss";
import tailwindcss, { Config } from "tailwindcss";
import resolveConfig from "tailwindcss/resolveConfig";
import { beforeAll, describe, expect, it } from "vitest";

import { cn } from "@/lib/utils";
import {
  OORT_COLOR_TOKENS,
  OortColorToken,
  OortUtility,
  oortClassNames,
  oortCssVar,
  oortKey,
  oortThemeExtension,
} from "./tokens";

const MODES = ["light", "dark"] as const;
type OortMode = (typeof MODES)[number];

const read = (path: string) =>
  readFileSync(new URL(path, import.meta.url), "utf8");
const mainScss = read("../main.scss");
const darkStart = mainScss.indexOf("\n  .dark {");

const definedIn = (scss: string) =>
  Array.from(
    scss.matchAll(/(--oort-[\w-]+): ([^;]+); \/\* (#[0-9A-F]{6}) \*\//g),
    ([, name, channels, figmaHex]) => ({ name, channels, figmaHex }),
  );

const DEFINED = {
  light: definedIn(mainScss.slice(0, darkStart)),
  dark: definedIn(mainScss.slice(darkStart)),
};

const HUES = ["cyan", "fuchsia", "lime", "pink", "teal", "violet", "yellow"];
const STATUSES = ["error", "success", "warning"];

const hslChannelsToHex = (channels: string) => {
  const [h, s, l] = channels
    .replaceAll("%", "")
    .split(" ")
    .map(Number)
    .map((v, i) => (i === 0 ? v : v / 100));
  const c = (1 - Math.abs(2 * l - 1)) * s;
  const x = c * (1 - Math.abs(((h / 60) % 2) - 1));
  const m = l - c / 2;
  const [r, g, b] =
    h < 60
      ? [c, x, 0]
      : h < 120
        ? [x, c, 0]
        : h < 180
          ? [0, c, x]
          : h < 240
            ? [0, x, c]
            : h < 300
              ? [x, 0, c]
              : [c, 0, x];
  return `#${[r, g, b]
    .map((v) =>
      Math.round((v + m) * 255)
        .toString(16)
        .padStart(2, "0"),
    )
    .join("")
    .toUpperCase()}`;
};

const oortHex = (token: OortColorToken, mode: OortMode) =>
  hslChannelsToHex(
    DEFINED[mode].find(({ name }) => name === oortCssVar(token))?.channels ??
      "",
  );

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

type Pair = [OortColorToken, OortColorToken, number];

const TEXT = 4.5;
const GRAPHIC = 3;

const t = (token: string) => token as OortColorToken;

const CONTRAST_PAIRS: Pair[] = [
  ...["text/primary", "text/secondary", "text/brand", "text/placeholder"]
    .flatMap((fg) =>
      [
        "background/primary",
        "background/primary-hover",
        "background/secondary",
        "background/subtle",
      ].map((bg) => [fg, bg]),
    )
    .map(([fg, bg]): Pair => [t(fg), t(bg), TEXT]),
  ...[
    "action/primary",
    "action/primary-hover",
    "action/primary-active",
  ].flatMap((bg): Pair[] => [
    [t("text/on-action"), t(bg), TEXT],
    [t("icon/on-action"), t(bg), GRAPHIC],
  ]),
  ...STATUSES.flatMap((s): Pair[] => [
    [t(`status/${s}/text`), t("background/primary"), TEXT],
    [t(`status/${s}/text`), t("background/subtle"), TEXT],
    [t("icon/on-color"), t(`status/${s}/tile`), GRAPHIC],
    [t(`status/${s}/mark`), t("background/primary"), GRAPHIC],
    [t(`status/${s}/default`), t("background/primary"), GRAPHIC],
  ]),
  ...["icon/primary", "icon/secondary", "icon/brand"].flatMap((fg): Pair[] => [
    [t(fg), t("background/primary"), GRAPHIC],
    [t(fg), t("background/secondary"), GRAPHIC],
  ]),
  [t("icon/primary-hover"), t("background/primary-hover"), GRAPHIC],
  [t("icon/primary-active"), t("background/primary-active"), GRAPHIC],
  [t("icon/secondary-hover"), t("background/primary-hover"), GRAPHIC],
  [t("icon/secondary-active"), t("background/primary-active"), GRAPHIC],
  ...HUES.flatMap((h): Pair[] => [
    [t("icon/on-color"), t(`accent/${h}/tile`), GRAPHIC],
    [t(`accent/${h}/mark`), t("background/primary"), GRAPHIC],
  ]),
  [t("border/focus"), t("background/primary"), GRAPHIC],
  [t("border/strong"), t("background/primary"), GRAPHIC],
  ...[1, 2, 3, 4, 5, 6, 7]
    .map((i) => `chart/series-${i}`)
    .concat(["chart/error", "chart/success", "chart/warning"])
    .map((c): Pair => [t(c), t("background/primary"), GRAPHIC]),
];

// Pairs that miss design's contrast rule in the Figma values read on
// 23 Dec 2026. They are findings for design, so the values stay as designed;
// a fix in Figma turns the entry stale and the last test fails until it is removed.
const KNOWN_CONTRAST_GAPS = new Set([
  "light text/secondary on background/secondary",
  "light text/placeholder on background/secondary",
  "light status/success/mark on background/primary",
  "light status/success/default on background/primary",
  "light status/warning/mark on background/primary",
  "light status/warning/default on background/primary",
  ...HUES.map((h) => `light accent/${h}/mark on background/primary`),
  ...[1, 2, 3, 4, 5, 6, 7].map(
    (i) => `light chart/series-${i} on background/primary`,
  ),
  "light chart/success on background/primary",
  "light chart/warning on background/primary",
  "dark text/on-action on action/primary-hover",
]);

const failingPairs = () =>
  MODES.flatMap((mode) =>
    CONTRAST_PAIRS.filter(
      ([fg, bg, min]) => contrast(oortHex(fg, mode), oortHex(bg, mode)) < min,
    ).map(([fg, bg]) => `${mode} ${fg} on ${bg}`),
  );

describe("Oort color tokens", () => {
  it("main.scss defines every token once in light and once in dark", () => {
    const expected = OORT_COLOR_TOKENS.map(oortCssVar).sort();
    MODES.forEach((mode) => {
      expect(DEFINED[mode].map(({ name }) => name).sort(), mode).toEqual(
        expected,
      );
    });
    expect(mainScss.match(/--oort-[\w-]+:/g)).toHaveLength(
      expected.length * MODES.length,
    );
  });

  it("every value is the Figma color written next to it", () => {
    MODES.forEach((mode) => {
      DEFINED[mode].forEach(({ name, channels, figmaHex }) => {
        expect(hslChannelsToHex(channels), `${name} ${mode}`).toBe(figmaHex);
      });
    });
  });

  it("registers each group only for its own utilities", () => {
    expect(oortClassNames(t("text/primary"))).toEqual(["text-oort-primary"]);
    expect(oortClassNames(t("background/primary"))).toEqual([
      "bg-oort-primary",
    ]);
    expect(oortClassNames(t("border/focus"))).toEqual([
      "border-oort-focus",
      "divide-oort-focus",
      "ring-oort-focus",
      "outline-oort-focus",
    ]);
    expect(oortClassNames(t("status/warning/text"))).toEqual([
      "text-oort-status-warning",
    ]);
    expect(oortClassNames(t("status/warning/tile"))).toEqual([
      "bg-oort-status-warning-tile",
    ]);
    expect(oortClassNames(t("chart/series-1"))).toEqual([
      "bg-oort-chart-series-1",
      "fill-oort-chart-series-1",
      "stroke-oort-chart-series-1",
    ]);
  });

  it("gives every class to one token and repeats no word in it", () => {
    const classes = OORT_COLOR_TOKENS.flatMap(oortClassNames);
    expect(new Set(classes).size).toBe(classes.length);
    classes.forEach((className) => {
      const words = className.split("-");
      expect(new Set(words).size, className).toBe(words.length);
    });
  });

  it("meets design's contrast rule, apart from the known gaps", () => {
    expect(failingPairs().filter((p) => !KNOWN_CONTRAST_GAPS.has(p))).toEqual(
      [],
    );
  });

  it("lists no known gap that has been fixed", () => {
    const failing = new Set(failingPairs());
    expect([...KNOWN_CONTRAST_GAPS].filter((p) => !failing.has(p))).toEqual([]);
  });

  it("keeps an Oort color next to a text size in cn()", () => {
    expect(cn("text-sm", "text-oort-secondary")).toBe(
      "text-sm text-oort-secondary",
    );
    expect(cn("text-muted-slate", "text-oort-secondary")).toBe(
      "text-oort-secondary",
    );
    expect(cn("border", "border-oort-default")).toBe(
      "border border-oort-default",
    );
  });
});

// A variable path keeps tsc from pulling the untyped Tailwind config into the
// src project, which it has never type-checked.
const TAILWIND_CONFIG = "../../tailwind.config";

describe("Oort colors in the Tailwind config", () => {
  const extension = oortThemeExtension();
  let config: Config;
  let theme: Record<string, Record<string, unknown>>;
  let css = "";

  const compile = async (raw: string, input: string) =>
    (
      await postcss([
        tailwindcss({ ...config, content: [{ raw, extension: "html" }] }),
      ]).process(input, { from: undefined })
    ).css;

  beforeAll(async () => {
    config = (await import(/* @vite-ignore */ TAILWIND_CONFIG)).default;
    theme = resolveConfig(config).theme as unknown as typeof theme;
    const classes = OORT_COLOR_TOKENS.flatMap(oortClassNames);
    css = await compile(classes.join(" "), "@tailwind utilities;");
  });

  it("adds no Oort name to the shared colors, so old classes keep their meaning", () => {
    OORT_COLOR_TOKENS.forEach((token) => {
      expect(theme.colors[oortKey(token)], token).toBeUndefined();
    });
  });

  it("registers every Oort class with its variable", () => {
    (Object.keys(extension) as OortUtility[]).forEach((utility) => {
      Object.entries(extension[utility]).forEach(([key, value]) => {
        expect(theme[utility][key], `${utility} ${key}`).toBe(value);
      });
    });
  });

  it("generates every Oort class", () => {
    OORT_COLOR_TOKENS.forEach((token) => {
      oortClassNames(token).forEach((className) => {
        expect(css, className).toContain(`.${className} `);
      });
    });
  });

  it("generates no class for a token outside its group's utilities", async () => {
    const misuse = await compile(
      "bg-oort-placeholder text-oort-subtle",
      "@tailwind utilities;",
    );
    expect(misuse).not.toContain(".bg-oort-placeholder");
    expect(misuse).not.toContain(".text-oort-subtle");
  });
});
