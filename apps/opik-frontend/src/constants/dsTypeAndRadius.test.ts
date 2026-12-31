import { readFileSync } from "node:fs";
import postcss from "postcss";
import { twMerge } from "tailwind-merge";
import { Config } from "tailwindcss";
import { beforeAll, describe, expect, it } from "vitest";

import { cn } from "@/lib/utils";
import { compileTailwind, loadTailwindConfig } from "@/testing/compileTailwind";
import { DS_COLORS } from "./dsColors";
import { DS_BORDER_RADIUS, DS_FONT_SIZE } from "./dsTypeAndRadius";

const read = (path: string) =>
  readFileSync(new URL(path, import.meta.url), "utf8");
const mainScss = read("../main.scss");

const DEFINED = Array.from(
  mainScss.matchAll(/--ds-((?:font|radius)-[\w-]+): ([^;]+);/g),
  ([, name, value]) => ({ name, value }),
);

const valueOf = (name: string) => {
  const variable = DEFINED.find((variable) => variable.name === name);
  if (!variable) throw new Error(`--ds-${name} is not defined`);
  return variable.value;
};

// Inter isn't loaded at 600, so the browser paints headings at 700. Loading it
// also makes today's font-semibold text lighter; remove 600 here once that's done.
const KNOWN_MISSING_WEIGHTS = ["600"];

describe("DS 2.0 type and corners in main.scss", () => {
  it("defines the variables the Tailwind config uses, once each", () => {
    const used = Array.from(
      JSON.stringify([DS_FONT_SIZE, DS_BORDER_RADIUS]).matchAll(
        /var\(--ds-([\w-]+)\)/g,
      ),
      ([, name]) => name,
    );
    expect(DEFINED.map(({ name }) => name).sort()).toEqual(used.sort());
  });

  it("names each corner after its size", () => {
    DEFINED.filter(({ name }) => /^radius-\d+$/.test(name)).forEach(
      ({ name, value }) => {
        expect(parseInt(value), name).toBe(Number(name.split("-")[1]));
      },
    );
  });

  it("uses font weights that are loaded, apart from the known ones", () => {
    const [, loaded] = mainScss.match(/family=Inter:wght@([\d;]+)/) ?? [];
    const missing = DEFINED.filter(({ name }) => name.endsWith("-weight"))
      .map(({ value }) => value)
      .filter((weight) => !loaded.split(";").includes(weight));
    expect([...new Set(missing)]).toEqual(KNOWN_MISSING_WEIGHTS);
  });
});

const SAME_AS_TODAY = {
  "text-ds-body-medium": "comet-body-s",
  "text-ds-body-medium-strong": "comet-body-s-accented",
  "text-ds-body-small": "comet-body-xs",
  "text-ds-body-small-strong": "comet-body-xs-accented",
};

const appliedBy = (className: string): string[] => {
  const [, classes] =
    mainScss.match(new RegExp(`\\.${className} {\\s+@apply ([^;]+);`)) ?? [];
  return classes
    .split(" ")
    .flatMap((name) => (name.startsWith("comet-") ? appliedBy(name) : [name]));
};

describe("DS 2.0 type and corner classes", () => {
  let config: Config;

  const styleOf = async (classes: string[]) => {
    const compiled = await compileTailwind(config, classes);
    const style: Record<string, string> = {};
    classes.forEach((className) => {
      expect(compiled[className], className).toBeDefined();
      postcss.parse(compiled[className]).walkDecls(({ prop, value }) => {
        style[prop] = value.replace(/var\(--ds-([\w-]+)\)/g, (_, name) =>
          valueOf(name),
        );
      });
    });
    return style;
  };

  beforeAll(async () => {
    config = await loadTailwindConfig();
  });

  it.each(Object.entries(SAME_AS_TODAY))(
    "%s looks the same as %s",
    async (dsClass, cometClass) => {
      expect(await styleOf([dsClass])).toEqual(
        await styleOf(appliedBy(cometClass)),
      );
    },
  );

  it("set the size, line height, weight and corner of their variables", async () => {
    expect(await styleOf(["text-ds-heading-1", "rounded-ds-4"])).toEqual({
      "font-size": valueOf("font-heading-1-size"),
      "line-height": valueOf("font-heading-1-line-height"),
      "font-weight": valueOf("font-heading-1-weight"),
      "letter-spacing": "0em",
      "border-radius": valueOf("radius-4"),
    });
  });

  it("don't share a name with a text color", () => {
    const colors = Object.keys(DS_COLORS.textColor);
    expect(Object.keys(DS_FONT_SIZE).filter((k) => colors.includes(k))).toEqual(
      [],
    );
  });

  it("leave today's classes as they were", async () => {
    expect(await styleOf(["text-sm", "rounded-md"])).toEqual({
      "font-size": "0.875rem",
      "line-height": "1.25rem",
      "border-radius": "calc(var(--radius) - 2px)",
    });
  });
});

describe("cn() with DS 2.0 type and corners", () => {
  it.each(Object.keys(DS_FONT_SIZE))(
    "keeps text-%s next to a color",
    (name) => {
      ["text-muted-slate", "text-ds-secondary"].forEach((color) => {
        expect(cn(`text-${name}`, color)).toBe(`text-${name} ${color}`);
        expect(cn(color, `text-${name}`)).toBe(`${color} text-${name}`);
      });
    },
  );

  it("lets the last size or corner win", () => {
    expect(cn("text-sm", "text-ds-body-small")).toBe("text-ds-body-small");
    expect(cn("text-ds-body-small", "text-ds-body-small-strong")).toBe(
      "text-ds-body-small-strong",
    );
    expect(cn("rounded-md", "rounded-ds-4")).toBe("rounded-ds-4");
    expect(cn("rounded-ds-4", "rounded-t-ds-0")).toBe(
      "rounded-ds-4 rounded-t-ds-0",
    );
    expect(cn("rounded-t-ds-4", "rounded-ds-0")).toBe("rounded-ds-0");
  });

  it.each([
    "text-sm text-lg text-muted-slate text-primary",
    "comet-body-s text-light-slate comet-body-xs text-xs",
    "rounded-md rounded-full rounded-t-lg rounded",
    "text-xs/5 leading-4 text-[13px] text-foreground",
    "bg-ds-primary bg-primary text-ds-secondary text-sm",
  ])("treats today's classes as before: %s", (classes) => {
    expect(cn(classes)).toBe(twMerge(classes));
  });
});
