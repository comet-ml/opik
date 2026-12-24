import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import CostBreakdownHoverCard from "./CostBreakdownHoverCard";

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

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

const leaveChip = () =>
  fireEvent.pointerLeave(screen.getByText("<$0.01"), { pointerType: "mouse" });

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

  describe("counting opens", () => {
    const wait = (ms: number) =>
      act(() => {
        vi.advanceTimersByTime(ms);
      });

    const openCard = () => {
      hoverChip();
      wait(400);
      expect(screen.getByText("breakdown card")).toBeTruthy();
    };

    beforeEach(() => {
      vi.useFakeTimers();
      vi.mocked(trackEvent).mockClear();
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it("counts a breakdown kept open for a second, once", () => {
      renderChip();

      openCard();
      wait(999);
      expect(trackEvent).not.toHaveBeenCalled();
      wait(5000);

      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        OpikEvent.COST_BREAKDOWN_OPENED,
        { entity_type: "span" },
      );
    });

    it("doesn't count a breakdown the mouse only passes over", () => {
      renderChip();

      openCard();
      leaveChip();
      // A separate step for the 300 ms close delay: within one act() React renders the close only at the end.
      wait(300);
      expect(screen.queryByText("breakdown card")).toBeNull();
      wait(5000);

      expect(trackEvent).not.toHaveBeenCalled();
    });

    it("counts a second look as a second open", () => {
      renderChip();

      openCard();
      wait(1000);
      leaveChip();
      wait(1000);
      openCard();
      wait(1000);

      expect(trackEvent).toHaveBeenCalledTimes(2);
    });

    it("doesn't count a breakdown whose cost left the page while it was open", () => {
      const { unmount } = renderChip();

      openCard();
      unmount();
      wait(5000);

      expect(trackEvent).not.toHaveBeenCalled();
    });
  });
});
