import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import CellTooltipWrapper from "@/shared/DataTableCells/CellTooltipWrapper";
import { cn } from "@/lib/utils";
import { tooltipVariants } from "@/ui/tooltip";
import { newDesignTooltipVariants } from "@/ui/tooltip-new-design";
import DataTableTooltipContext from "./DataTableTooltipContext";

it.each([
  ["off", cn(tooltipVariants({ variant: "default" }))],
  ["on", newDesignTooltipVariants({ variant: "default" })],
])(
  "shows a cut-off cell in full with the new design %s",
  async (state, className) => {
    const text = "Who is our main contact at Greenleaf?";
    render(
      <NewDesignContext.Provider value={state === "on"}>
        <DataTableTooltipContext delayDuration={0}>
          <CellTooltipWrapper content={text}>
            <span>Who is our…</span>
          </CellTooltipWrapper>
        </DataTableTooltipContext>
      </NewDesignContext.Provider>,
    );
    fireEvent.mouseEnter(screen.getByText("Who is our…"));
    expect((await screen.findByText(text)).className).toBe(className);
  },
);
