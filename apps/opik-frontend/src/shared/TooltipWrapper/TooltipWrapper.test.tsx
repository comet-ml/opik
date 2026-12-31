import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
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
