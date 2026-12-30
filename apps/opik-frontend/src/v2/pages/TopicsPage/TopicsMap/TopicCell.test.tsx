import React from "react";
import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  NO_CHANGE_REASON,
  TopicTrend,
} from "@/v2/pages/TopicsPage/helpers/trend";
import TopicCell from "./TopicCell";

const trendOf = (sharePoints: number | null): TopicTrend => ({
  sharePoints,
  noChange: sharePoints === null ? NO_CHANGE_REASON.tooYoung : null,
});

const renderCell = (
  overrides: Partial<React.ComponentProps<typeof TopicCell>> = {},
) => {
  const onSelect = vi.fn();
  render(
    <ul>
      <TopicCell
        topic={makeTopic()}
        position={2}
        trend={trendOf(12)}
        rect={{ x: 0, y: 0, width: 200, height: 120 }}
        selected={false}
        panelId="topic-panel"
        onSelect={onSelect}
        onCardShow={vi.fn()}
        onCardHide={vi.fn()}
        {...overrides}
      />
    </ul>,
  );
  return { onSelect, button: screen.getByRole("button") };
};

describe("TopicCell", () => {
  it("shows the name and the share, not when the topic was created", () => {
    const { button } = renderCell({ topic: makeTopic({ is_new: true }) });
    expect(button).toHaveTextContent(
      /^2Plan a garden layout30% share \(↑12pp\)$/,
    );
    expect(button).toHaveAccessibleName(
      "2. Plan a garden layout, 30% share, share up 12 points in the last 7 days",
    );
  });

  it("marks the selected topic, points at the panel and selects on click", () => {
    const { button, onSelect } = renderCell({ selected: true });
    expect(button).toHaveAttribute("aria-current", "true");
    expect(button).toHaveAttribute("aria-controls", "topic-panel");
    fireEvent.click(button);
    expect(onSelect).toHaveBeenCalledWith("t1");
  });

  it.each([
    [139, 120, "line-clamp-3"],
    [140, 120, "line-clamp-2"],
    [139, 78, "line-clamp-2"],
  ])("clamps the name of a %ix%i cell with %s", (width, height, clamp) => {
    renderCell({ rect: { x: 0, y: 0, width, height } });
    const name = screen.getByText("Plan a garden layout");
    expect(name).toHaveClass(clamp);
    expect(name).not.toHaveClass(
      clamp === "line-clamp-3" ? "line-clamp-2" : "line-clamp-3",
    );
  });
});
