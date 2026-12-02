import React from "react";
import { describe, expect, it, vi } from "vitest";
import { act, fireEvent, render, screen } from "@testing-library/react";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { TooltipProvider } from "@/ui/tooltip";
import TopicsMap from "./TopicsMap";

// happy-dom never fires ResizeObserver: give the map a width so it lays out its tiles.
vi.mock("@/hooks/useObserveResizeNode", () => ({
  useObserveResizeNode: (
    onChange: (node: { clientWidth: number }) => void,
  ) => ({
    ref: (node: HTMLElement | null) => node && onChange({ clientWidth: 600 }),
  }),
}));

const HOUR = 60 * 60 * 1000;

const renderMap = (lastRunAt?: string) => {
  render(
    <TooltipProvider>
      <TopicsMap
        topics={[
          makeTopic({ id: "t1", name: "Plan a garden", count: 200 }),
          makeTopic({
            id: "t2",
            name: "Grow tomatoes",
            definition: "Questions about growing tomatoes.",
            rank: 2,
            count: 100,
          }),
        ]}
        trends={{ t1: { sharePoints: 12, noChange: null } }}
        sort={TOPICS_SORT.volume}
        onSortChange={vi.fn()}
        onSelect={vi.fn()}
        panelId="topic-panel"
        totalTraces={300}
        otherCount={0}
        today="2026-11-04"
        lastRunAt={lastRunAt}
      />
    </TooltipProvider>,
  );
  const [garden, tomatoes] = screen.getAllByRole("button", { name: /^\d\./ });
  return {
    garden,
    tomatoes,
    map: screen.getByRole("list", { name: "Topics" }),
  };
};

const card = () => screen.queryByRole("dialog");

describe("TopicsMap hover card", () => {
  it("opens on keyboard focus with the topic's details, moves with focus and closes on Esc and on blur", () => {
    const { garden, tomatoes } = renderMap();
    act(() => garden.focus());
    expect(card()).toHaveTextContent(
      "Requests to plan the layout of a garden.",
    );
    expect(card()).toHaveTextContent("30% share (↑12pp)");
    expect(garden).toHaveAttribute("aria-describedby", card()!.id);
    act(() => tomatoes.focus());
    expect(card()).toHaveTextContent("Questions about growing tomatoes.");
    expect(garden).not.toHaveAttribute("aria-describedby");
    fireEvent.keyDown(document, { key: "Escape" });
    expect(card()).toBeNull();
    act(() => garden.focus());
    expect(card()).not.toBeNull();
    act(() => garden.blur());
    expect(card()).toBeNull();
  });

  it("opens at once for a mouse, swaps topics without closing, closes when the pointer leaves the map, never opens for a touch", () => {
    const { garden, tomatoes, map } = renderMap();
    fireEvent.pointerEnter(garden, { pointerType: "touch" });
    expect(card()).toBeNull();
    fireEvent.pointerEnter(garden, { pointerType: "mouse" });
    const opened = card();
    expect(opened).toHaveTextContent("Plan a garden");
    fireEvent.pointerLeave(garden, {
      pointerType: "mouse",
      relatedTarget: tomatoes,
    });
    fireEvent.pointerEnter(tomatoes, { pointerType: "mouse" });
    expect(card()).toBe(opened);
    expect(card()).toHaveTextContent("Grow tomatoes");
    fireEvent.pointerLeave(map, { pointerType: "mouse" });
    expect(card()).toBeNull();
  });
});

describe("TopicsMap updated label", () => {
  it("shows when the topics last updated", () => {
    renderMap(new Date(Date.now() - 3 * HOUR).toISOString());
    const label = screen.getByText("Updated 3h ago");
    expect(label).not.toHaveAttribute("aria-description");
  });

  it("warns when the nightly update has not run for two days", () => {
    renderMap(new Date(Date.now() - 3 * 24 * HOUR).toISOString());
    expect(screen.getByText("Updated 3d ago")).toHaveAttribute(
      "aria-description",
      expect.stringContaining("skips projects with too few traces"),
    );
  });
});
