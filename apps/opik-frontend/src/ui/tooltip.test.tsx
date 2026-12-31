import React from "react";
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import {
  Tooltip,
  TooltipContent,
  TooltipContentProps,
  TooltipPortal,
  TooltipProvider,
  TooltipTrigger,
  tooltipVariants,
} from "@/ui/tooltip";

const classesOf = (props: TooltipContentProps, newDesign: boolean) => {
  render(
    <NewDesignContext.Provider value={newDesign}>
      <TooltipProvider>
        <Tooltip open>
          <TooltipTrigger>Row size</TooltipTrigger>
          <TooltipPortal>
            <TooltipContent {...props}>Row size</TooltipContent>
          </TooltipPortal>
        </Tooltip>
      </TooltipProvider>
    </NewDesignContext.Provider>,
  );
  return screen.getByRole("tooltip").className;
};

describe("TooltipContent with the new design off", () => {
  it.each(["default", "hotkey", undefined] as const)(
    "keeps today's look (%s)",
    (variant) => {
      expect(classesOf({ variant, className: "max-w-fit p-0" }, false)).toBe(
        cn(tooltipVariants({ variant }), "max-w-fit p-0"),
      );
    },
  );
});

describe("TooltipContent with the new design on", () => {
  it.each(["default", "hotkey", undefined] as const)(
    "draws one light surface (%s)",
    (variant) => {
      const classes = classesOf({ variant }, true).split(" ");
      expect(classes).toEqual(
        expect.arrayContaining([
          "rounded-ds-2",
          "border-ds-default",
          "bg-ds-subtle",
          "text-ds-body-small",
          "text-ds-primary",
          "max-w-xs",
        ]),
      );
      expect(classes).not.toContain("bg-tooltip");
    },
  );

  it("lets className win, as today", () => {
    const classes = classesOf({ className: "max-w-fit p-0" }, true).split(" ");
    expect(classes).toEqual(expect.arrayContaining(["max-w-fit", "p-0"]));
    ["max-w-xs", "px-1.5", "py-0.5"].forEach((overridden) =>
      expect(classes).not.toContain(overridden),
    );
  });
});
