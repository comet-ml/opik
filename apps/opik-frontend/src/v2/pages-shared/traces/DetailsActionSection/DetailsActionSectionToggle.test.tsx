import React from "react";
import { render, screen } from "@testing-library/react";
import { expect, it, vi } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";
import { TooltipProvider } from "@/ui/tooltip";
import DetailsActionSectionToggle, {
  ButtonLayoutSize,
} from "./DetailsActionSectionToggle";
import { DetailsActionSection } from "./types";

it.each([
  [
    "off",
    "flex h-5 min-w-5 items-center justify-center rounded-sm border bg-background px-1 text-xs text-muted-foreground",
  ],
  ["on", newDesignHotkeyClass],
])("draws its hotkey with the new design %s", (state, className) => {
  render(
    <NewDesignContext.Provider value={state === "on"}>
      <TooltipProvider>
        <DetailsActionSectionToggle
          activeSection={null}
          setActiveSection={vi.fn()}
          layoutSize={ButtonLayoutSize.Large}
          type={DetailsActionSection.Annotate}
          hotkey="A"
        />
      </TooltipProvider>
    </NewDesignContext.Provider>,
  );
  expect(screen.getByText("A").className).toBe(className);
});
