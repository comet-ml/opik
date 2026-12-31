import React from "react";
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { HotkeyDisplay, hotkeyDisplayVariants } from "@/ui/hotkey-display";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";

const LOOKS = (["default", "outline"] as const).flatMap((variant) =>
  (["default", "2xs", "xs", "sm", "lg"] as const).map(
    (size) => [variant, size] as const,
  ),
);

const renderHotkey = (
  props: Omit<React.ComponentProps<typeof HotkeyDisplay>, "hotkey">,
  newDesign: boolean,
) => {
  render(
    <NewDesignContext.Provider value={newDesign}>
      <HotkeyDisplay hotkey="J" {...props} />
    </NewDesignContext.Provider>,
  );
  return screen.getByText("J");
};

describe("HotkeyDisplay", () => {
  it.each(LOOKS)(
    "keeps today's look with the new design off (%s, %s)",
    (variant, size) => {
      expect(
        renderHotkey({ variant, size, className: "ml-1" }, false).className,
      ).toBe(cn(hotkeyDisplayVariants({ variant, size, className: "ml-1" })));
    },
  );

  it.each(LOOKS)(
    "has one look with the new design on (%s, %s)",
    (variant, size) => {
      expect(
        renderHotkey({ variant, size, className: "ml-1" }, true).className,
      ).toBe(`${newDesignHotkeyClass} ml-1`);
    },
  );
});
