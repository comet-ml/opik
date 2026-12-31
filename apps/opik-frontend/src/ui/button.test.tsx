import { render, screen } from "@testing-library/react";
import { Plus } from "lucide-react";
import { afterEach, describe, expect, it, vi } from "vitest";

import {
  NEW_DESIGN_STORAGE_KEY,
  NewDesignContext,
  readNewDesignSwitch,
} from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { Button, ButtonProps, buttonVariants } from "@/ui/button";

const renderButton = (props: ButtonProps, newDesign?: boolean) => {
  const button = <Button {...props} data-testid="button" />;
  render(
    newDesign === undefined ? (
      button
    ) : (
      <NewDesignContext.Provider value={newDesign}>
        {button}
      </NewDesignContext.Provider>
    ),
  );
  return screen.getByTestId("button");
};

const classesOf = (props: ButtonProps, newDesign?: boolean) =>
  Array.from(renderButton(props, newDesign).classList);

const VARIANTS = [
  "default",
  "special",
  "destructive",
  "outline",
  "secondary",
  "ghost",
  "ghostInverted",
  "minimal",
  "link",
  "tableLink",
] as const;

describe("Button with the new design off", () => {
  it.each(VARIANTS)("keeps today's look by default (%s)", (variant) => {
    const button = renderButton({
      variant,
      size: "sm",
      className: "px-0",
      children: ["Save ", 2],
    });
    expect(button.className).toBe(
      cn(buttonVariants({ variant, size: "sm" }), "px-0"),
    );
    expect(button.innerHTML).toBe("Save 2");
  });

  it("draws destructive as today's destructive variant", () => {
    expect(renderButton({ destructive: true }).className).toBe(
      cn(buttonVariants({ variant: "destructive" })),
    );
  });
});

describe("Button with the new design on", () => {
  it.each([
    ["default", "bg-ds-inverse"],
    ["special", "bg-ds-inverse"],
    ["outline", "border-ds-default"],
    ["secondary", "border-ds-default"],
    ["destructive", "border-ds-status-error"],
    ["ghost", "hover:bg-ds-primary-hover"],
    ["minimal", "hover:bg-ds-primary-hover"],
    ["link", "underline"],
    ["tableLink", "underline"],
  ] as const)("draws %s with %s", (variant, expected) => {
    const classes = classesOf({ variant }, true);
    expect(classes).toContain(expected);
    expect(classes).toContain("h-6");
  });

  it("fills a destructive main button with red", () => {
    const classes = classesOf({ destructive: true }, true);
    expect(classes).toContain("bg-ds-status-error-text");
    expect(classes).not.toContain("bg-ds-inverse");
  });

  it.each([
    ["lg", "h-6"],
    ["default", "h-6"],
    ["icon-lg", "size-6"],
    ["icon-2xs", "size-6"],
    ["3xs", "h-4"],
    ["icon-4xs", "size-4"],
  ] as const)("turns size %s into %s", (size, expected) => {
    expect(classesOf({ size }, true)).toContain(expected);
  });

  it("keeps the text size next to the text color", () => {
    expect(classesOf({}, true)).toEqual(
      expect.arrayContaining([
        "text-ds-body-small-strong",
        "text-ds-on-inverse",
      ]),
    );
  });

  it("lets className win, as today", () => {
    const classes = classesOf({ className: "h-auto px-0" }, true);
    expect(classes).toEqual(expect.arrayContaining(["h-auto", "px-0"]));
    expect(classes).not.toContain("h-6");
  });

  it("keeps today's look for the dark selection bars", () => {
    expect(renderButton({ variant: "ghostInverted" }, true).className).toBe(
      cn(buttonVariants({ variant: "ghostInverted" })),
    );
  });

  it("pads each run of text and leaves icons alone", () => {
    const { children } = renderButton(
      { children: [<Plus key="icon" />, "Compare (", 3, ")"] },
      true,
    );
    expect(Array.from(children, (child) => child.tagName)).toEqual([
      "svg",
      "SPAN",
    ]);
    expect(children[1].textContent).toBe("Compare (3)");
  });

  it("pads the text inside the element it is slotted onto", () => {
    const link = renderButton(
      { asChild: true, variant: "link", children: <a href="/docs">Docs</a> },
      true,
    );
    expect(link.tagName).toBe("A");
    expect(link.innerHTML).toBe('<span class="px-0.5">Docs</span>');
  });
});

describe("the local storage switch", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    localStorage.removeItem(NEW_DESIGN_STORAGE_KEY);
  });

  it("is off until local storage says true", () => {
    expect(readNewDesignSwitch()).toBe(false);
    localStorage.setItem(NEW_DESIGN_STORAGE_KEY, "false");
    expect(readNewDesignSwitch()).toBe(false);
    localStorage.setItem(NEW_DESIGN_STORAGE_KEY, "true");
    expect(readNewDesignSwitch()).toBe(true);
  });

  it("stays off when the browser blocks local storage", () => {
    vi.stubGlobal("localStorage", {
      getItem: () => {
        throw new Error("blocked");
      },
    });
    expect(readNewDesignSwitch()).toBe(false);
    vi.unstubAllGlobals();
  });
});
