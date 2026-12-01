import React from "react";
import { describe, expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  NO_CHANGE_REASON,
  TopicTrend,
} from "@/v2/pages/TopicsPage/helpers/trend";
import TopicHoverCard from "./TopicHoverCard";

const renderCard = (trend?: TopicTrend, labelledFrom?: string) =>
  render(
    <TopicHoverCard
      topic={makeTopic()}
      position={3}
      trend={trend}
      labelledFrom={labelledFrom}
    />,
  );

describe("TopicHoverCard", () => {
  it.each<[string, TopicTrend, string]>([
    [
      "a large change",
      { sharePoints: 12.4, noChange: null },
      "30% share (↑12pp)",
    ],
    ["no change up to 5pp", { sharePoints: 5.4, noChange: null }, "30% share"],
    [
      "the reason when there is nothing to compare",
      { sharePoints: null, noChange: NO_CHANGE_REASON.tooYoung },
      "30% share (Shows after 14 days of data)",
    ],
  ])("shows %s next to the share", (_, trend, text) => {
    renderCard(trend);
    expect(screen.getByText("30% share").parentElement?.textContent).toBe(text);
  });

  // The series ends today (Nov 04), which the sparkline leaves out.
  it.each([
    ["no sparkline when only today is labelled", "2026-11-04", 0],
    ["a flat sparkline for one labelled day", "2026-11-03", 1],
  ])("draws %s", (_, labelledFrom, count) => {
    const { container } = renderCard(undefined, labelledFrom);
    expect(
      container.querySelectorAll("svg[viewBox='0 0 300 35']"),
    ).toHaveLength(count);
  });
});
