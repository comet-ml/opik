import React from "react";
import { describe, expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { SHARE_HINT } from "@/v2/pages/TopicsPage/constants";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  NO_CHANGE_REASON,
  TopicTrend,
} from "@/v2/pages/TopicsPage/helpers/trend";
import TopicChanges from "./TopicChanges";

const withChange = (sharePoints: number): TopicTrend => ({
  sharePoints,
  noChange: null,
});

const withoutChange = (reason: NO_CHANGE_REASON): TopicTrend => ({
  sharePoints: null,
  noChange: reason,
});

const renderChanges = (trend: TopicTrend) => {
  render(
    <TopicChanges
      topic={makeTopic({ share: 0.18, count: 412 })}
      trend={trend}
    />,
    { wrapper: TooltipProvider },
  );
  const card = (title: string) => screen.getByText(title).closest("div")!;
  return { traffic: card("Traffic"), weekly: card("Weekly change") };
};

describe("TopicChanges", () => {
  it("shows the 30-day share and traces in the Traffic card", () => {
    const { traffic } = renderChanges(withChange(12));
    expect(traffic).toHaveTextContent(/^Traffic18% share412 traces$/);
    expect(screen.getByText("18% share")).toHaveAttribute(
      "aria-description",
      SHARE_HINT,
    );
  });

  it.each([
    ["a rise", 12.4, "+12pp"],
    ["a fall", -3.6, "−4pp"],
    ["no change", 0.2, "±0pp"],
  ])("shows %s in points against the prior 7 days", (_, points, text) => {
    const { weekly } = renderChanges(withChange(points));
    expect(weekly).toHaveTextContent(
      new RegExp(`^Weekly change${text.replace("+", "\\+")}vs prior 7 days$`),
    );
  });

  it.each([
    [NO_CHANGE_REASON.tooYoung, "Shows after 14 days of data"],
    [NO_CHANGE_REASON.noRecentTraces, "No traces in the last 7 days"],
    [NO_CHANGE_REASON.tooFewTraces, "Too few traces to compare weeks"],
  ])("says why there is no change: %s", (reason, text) => {
    const { weekly } = renderChanges(withoutChange(reason));
    expect(weekly).toHaveTextContent(`Weekly change–${text}`);
  });
});
