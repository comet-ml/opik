import React from "react";
import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import CostBreakdownHoverCard from "./CostBreakdownHoverCard";

vi.mock("./CostBreakdownContent", () => ({
  default: () => <div>breakdown card</div>,
}));

const span = {
  model: "gpt-4.1-mini",
  provider: "openai",
  total_estimated_cost: 0.0000114,
};

const renderChip = (cost = span.total_estimated_cost) =>
  render(
    <TooltipProvider>
      <CostBreakdownHoverCard
        target={{ kind: "span", span: { ...span, total_estimated_cost: cost } }}
        tooltip="Estimated cost $0.0000114"
      >
        <span>&lt;$0.01</span>
      </CostBreakdownHoverCard>
    </TooltipProvider>,
  );

const hoverChip = () =>
  fireEvent.pointerEnter(screen.getByText("<$0.01"), { pointerType: "mouse" });

describe("CostBreakdownHoverCard", () => {
  it("opens the breakdown on hover", async () => {
    renderChip();

    hoverChip();

    await waitFor(() =>
      expect(screen.getByText("breakdown card")).toBeTruthy(),
    );
  });

  it("has nothing to break down for a cost of 0", async () => {
    renderChip(0);

    hoverChip();
    await new Promise((resolve) => setTimeout(resolve, 600));

    expect(screen.queryByText("breakdown card")).toBeNull();
  });
});
