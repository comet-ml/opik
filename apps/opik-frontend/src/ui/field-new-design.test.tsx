import * as React from "react";
import { render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import {
  NEW_DESIGN_STORAGE_KEY,
  NewDesignContext,
} from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import {
  AutoGrowTextarea,
  AutoGrowTextareaProps,
} from "@/ui/auto-grow-textarea";
import { Input, InputProps } from "@/ui/input";
import { Select, SelectTrigger, SelectValue } from "@/ui/select";
import { Textarea, TextareaProps } from "@/ui/textarea";

const renderField = (field: React.ReactNode, newDesign: boolean) => {
  render(
    <NewDesignContext.Provider value={newDesign}>
      {field}
    </NewDesignContext.Provider>,
  );
  return screen.getByTestId("field");
};

const input = (props: InputProps, newDesign: boolean) =>
  renderField(<Input {...props} data-testid="field" />, newDesign);

const textarea = (props: TextareaProps, newDesign: boolean) =>
  renderField(<Textarea {...props} data-testid="field" />, newDesign);

const autoGrow = (props: Partial<AutoGrowTextareaProps>, newDesign: boolean) =>
  renderField(
    <AutoGrowTextarea value="" {...props} data-testid="field" />,
    newDesign,
  );

const select = (className: string | undefined, newDesign: boolean) =>
  renderField(
    <Select>
      <SelectTrigger className={className} data-testid="field">
        <SelectValue placeholder="Pick one" />
      </SelectTrigger>
    </Select>,
    newDesign,
  );

const classesOf = (element: HTMLElement) => Array.from(element.classList);

const TODAY_INPUT =
  "flex w-full rounded-md bg-background text-sm text-foreground file:border-0 file:bg-transparent file:text-sm file:font-medium placeholder:text-light-slate focus-visible:outline-none disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray";
const TODAY_BORDER =
  "border border-border invalid:border-warning hover:shadow-sm focus-visible:border-primary focus-visible:invalid:border-warning hover:disabled:shadow-none";
const TODAY_TEXTAREA =
  "flex min-h-44 w-full rounded-md border border-input bg-background px-3 py-2 text-sm placeholder:text-light-slate invalid:border-warning hover:shadow-sm focus-visible:border-primary focus-visible:outline-none focus-visible:invalid:border-warning disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray hover:disabled:shadow-none";
const TODAY_AUTO_GROW =
  "flex w-full resize-none overflow-hidden rounded-md bg-background text-sm text-foreground placeholder:text-light-slate focus-visible:outline-none disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray";
const TODAY_SELECT =
  "group flex h-10 w-full gap-2 items-center justify-between rounded-md border border-input bg-background px-3 py-2 text-sm placeholder:text-light-slate focus:outline-none focus:border-primary hover:shadow-sm hover:disabled:shadow-none disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray [&>span]:line-clamp-1";

const VARIANTS = {
  default: `${TODAY_INPUT} ${TODAY_BORDER}`,
  ghost: TODAY_INPUT,
  unstyled: "",
} as const;

const DIMENSIONS = {
  default: "h-10 px-3 py-2",
  sm: "h-8 px-3 pb-1.5 pt-1",
  xs: "h-6 px-3 py-1 text-xs",
  none: "",
} as const;

const keysOf = <T extends object>(object: T) =>
  Object.keys(object) as (keyof T)[];

const INPUT_CASES = keysOf(VARIANTS).flatMap((variant) =>
  keysOf(DIMENSIONS).map((dimension) => [variant, dimension] as const),
);

describe("fields with the new design off", () => {
  it.each(INPUT_CASES)("keep today's Input (%s, %s)", (variant, dimension) => {
    expect(
      input({ variant, dimension, className: "border-destructive pl-8" }, false)
        .className,
    ).toBe(
      cn(
        VARIANTS[variant],
        DIMENSIONS[dimension],
        "border-destructive",
        "pl-8",
      ),
    );
  });

  it("keep today's Input when no variant is given", () => {
    expect(input({}, false).className).toBe(
      `${VARIANTS.default} ${DIMENSIONS.default}`,
    );
  });

  it("keep today's Textarea", () => {
    expect(textarea({}, false).className).toBe(TODAY_TEXTAREA);
  });

  it.each([
    ["default", "default", `${TODAY_BORDER} min-h-10 px-3 py-2 leading-6`],
    ["default", "sm", `${TODAY_BORDER} min-h-8 px-3 py-1.5 leading-5`],
    ["ghost", "default", "min-h-10 px-3 py-2 leading-6"],
    ["ghost", "sm", "min-h-8 px-3 py-1.5 leading-5"],
  ] as const)(
    "keep today's AutoGrowTextarea (%s, %s)",
    (variant, dimension, expected) => {
      expect(autoGrow({ variant, dimension }, false).className).toBe(
        `${TODAY_AUTO_GROW} ${expected}`,
      );
    },
  );

  it("keep today's Select box and its arrow", () => {
    const box = select("data-[placeholder]:text-light-slate", false);
    expect(box.className).toBe(
      `${TODAY_SELECT} data-[placeholder]:text-light-slate`,
    );
    expect(classesOf(box.querySelector("svg") as never)).toEqual(
      expect.arrayContaining(["size-3.5", "text-foreground", "opacity-50"]),
    );
  });
});

describe("fields with the new design on", () => {
  it.each(["default", "sm", "xs"] as const)(
    "draw every Input 24px high (%s)",
    (dimension) => {
      const classes = classesOf(input({ dimension }, true));
      expect(classes).toEqual(
        expect.arrayContaining([
          "h-6",
          "rounded-ds-2",
          "text-ds-body-small",
          "text-ds-primary",
          "border-ds-default",
          "hover:border-ds-default-hover",
          "focus-visible:border-ds-focus",
          "invalid:border-ds-status-error",
          "enabled:read-only:bg-ds-subtle",
          "disabled:bg-ds-secondary",
        ]),
      );
    },
  );

  it("leave the height of dimension none to the caller", () => {
    const classes = classesOf(input({ dimension: "none" }, true));
    expect(classes).toContain("border-ds-default");
    expect(classes).not.toContain("h-6");
    expect(classes).not.toContain("px-1.25");
  });

  it("draw a ghost Input with no border and no fill", () => {
    const { className } = input({ variant: "ghost" }, true);
    expect(className).toContain("h-6");
    expect(className).toContain("bg-transparent");
    expect(className).not.toMatch(/border-ds|bg-ds/);
  });

  it("leave an unstyled Input as it is today", () => {
    expect(
      input(
        { variant: "unstyled", dimension: "none", className: "border" },
        true,
      ).className,
    ).toBe("border");
  });

  it("draw Textarea with three lines and no resize handle", () => {
    expect(classesOf(textarea({}, true))).toEqual(
      expect.arrayContaining(["min-h-18", "resize-none", "border-ds-default"]),
    );
  });

  it.each(["default", "sm"] as const)(
    "start AutoGrowTextarea at one line (%s)",
    (dimension) => {
      const classes = classesOf(autoGrow({ dimension }, true));
      expect(classes).toEqual(
        expect.arrayContaining(["min-h-6", "border-ds-default"]),
      );
    },
  );

  it("draw the Select box like an Input, also focused while it is open", () => {
    const box = select(undefined, true);
    expect(classesOf(box)).toEqual(
      expect.arrayContaining([
        "h-6",
        "border-ds-default",
        "focus:border-ds-focus",
        "data-[state=open]:border-ds-focus",
        "[&:where([data-placeholder])]:text-ds-placeholder",
      ]),
    );
    expect(classesOf(box.querySelector("svg") as never)).toContain("size-3");
  });

  it("let className win, as today", () => {
    const classes = classesOf(
      input({ className: "h-8 pl-8 border-0 text-sm" }, true),
    );
    expect(classes).toEqual(
      expect.arrayContaining(["h-8", "pl-8", "border-0", "text-sm"]),
    );
    expect(classes).not.toContain("h-6");
    expect(classes).not.toContain("text-ds-body-small");
  });

  it.each([
    ["Input", (className: string) => input({ className }, true)],
    ["Textarea", (className: string) => textarea({ className }, true)],
    ["AutoGrowTextarea", (className: string) => autoGrow({ className }, true)],
    ["Select", (className: string) => select(className, true)],
  ] as const)(
    "keep a caller's error border red on hover (%s)",
    (_, renderWith) => {
      const classes = classesOf(renderWith("border-destructive"));
      expect(classes).toEqual(
        expect.arrayContaining([
          "border-ds-status-error",
          "hover:border-ds-status-error",
        ]),
      );
      expect(classes).not.toContain("hover:border-ds-default-hover");
    },
  );

  it("keep an error border red in focus where the caller asks for it", () => {
    expect(
      classesOf(
        input(
          {
            className:
              "!border-destructive focus-visible:!border-destructive pl-8",
          },
          true,
        ),
      ),
    ).toEqual(
      expect.arrayContaining([
        "!border-ds-status-error",
        "focus-visible:!border-ds-status-error",
        "pl-8",
      ]),
    );
  });

  it("turn the placeholder color that SelectBox sets into the new one", () => {
    const { className } = select(
      "data-[placeholder]:text-light-slate data-[placeholder]:dark:disabled:text-muted-gray",
      true,
    );
    expect(className).toContain("text-ds-placeholder");
    expect(className).not.toMatch(/light-slate|muted-gray/);
  });
});

describe("TEXT_AREA_CLASSES", () => {
  afterEach(() => {
    localStorage.removeItem(NEW_DESIGN_STORAGE_KEY);
    vi.resetModules();
  });

  it("follows the switch as it was when the page loaded", async () => {
    vi.resetModules();
    expect((await import("@/ui/textarea")).TEXT_AREA_CLASSES).toBe(
      TODAY_TEXTAREA,
    );

    localStorage.setItem(NEW_DESIGN_STORAGE_KEY, "true");
    vi.resetModules();
    expect((await import("@/ui/textarea")).TEXT_AREA_CLASSES).toContain(
      "border-ds-default",
    );
  });
});
