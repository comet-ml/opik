import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { NewDesignContext } from "@/contexts/new-design";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";
import { TooltipProvider } from "@/ui/tooltip";
import TooltipWrapper from "./TooltipWrapper";

const hoverAndLeave = async (nonInteractive: boolean) => {
  render(
    <TooltipProvider delayDuration={0}>
      <TooltipWrapper content="Full text" nonInteractive={nonInteractive}>
        <span>Row</span>
      </TooltipWrapper>
    </TooltipProvider>,
  );
  const trigger = screen.getByText("Row");
  fireEvent.pointerMove(trigger);
  await screen.findByRole("tooltip");
  fireEvent.pointerLeave(trigger);
};

describe("TooltipWrapper", () => {
  it("closes a non-interactive tooltip as soon as the pointer leaves the trigger", async () => {
    await hoverAndLeave(true);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("keeps a default tooltip open, so the pointer can move onto it", async () => {
    await hoverAndLeave(false);
    expect(screen.getByRole("tooltip")).toBeInTheDocument();
  });
});

const openTooltip = (hotkeys: string[] | undefined, newDesign: boolean) => {
  render(
    <NewDesignContext.Provider value={newDesign}>
      <TooltipProvider>
        <TooltipWrapper content="Submit" hotkeys={hotkeys} defaultOpen>
          <span>Row</span>
        </TooltipWrapper>
      </TooltipProvider>
    </NewDesignContext.Provider>,
  );
  return screen.getByRole("tooltip");
};

const TODAYS_KEYCAP =
  "flex h-5 min-w-5 items-center justify-center rounded-sm border border-light-slate px-1 text-light-slate";

describe("TooltipWrapper with the new design off", () => {
  it("shows only the label without hotkeys", () => {
    expect(openTooltip(undefined, false).innerHTML).toBe("Submit");
  });

  it("keeps the outlined keycaps, the plus and the arrow", () => {
    const tooltip = openTooltip(["⌘", "⏎"], false);
    expect(tooltip.children).toHaveLength(2);
    expect(tooltip.children[0].outerHTML).toBe(
      `<div class="ml-2 flex gap-1"><div class="${TODAYS_KEYCAP}">⌘</div><div class="text-light-slate">+</div><div class="${TODAYS_KEYCAP}">⏎</div></div>`,
    );
    expect(tooltip.children[1].querySelector("svg.fill-tooltip")).toBeTruthy();
  });
});

describe("TooltipWrapper with the new design on", () => {
  it("puts the keycaps side by side, with no plus and no arrow", () => {
    expect(openTooltip(["⌘", "⏎"], true).innerHTML).toBe(
      `Submit<span class="${newDesignHotkeyClass}">⌘</span><span class="${newDesignHotkeyClass}">⏎</span>`,
    );
  });

  it.each([[undefined], [[]]])("shows only the label for %j", (hotkeys) => {
    expect(openTooltip(hotkeys, true).innerHTML).toBe("Submit");
  });
});
