import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { NO_CHANGE_REASON } from "@/v2/pages/TopicsPage/helpers/trend";

vi.mock("@/v2/pages/TopicsPage/TopicPanel/TopicOccurrence", () => ({
  default: () => null,
}));

vi.mock("@/v2/pages/TopicsPage/TopicPanel/TopicSampleTraces", () => ({
  default: () => null,
}));

vi.mock("@/v2/pages/TopicsPage/TopicPanel/TopicKpis", () => ({
  default: ({ projectId }: { projectId: string }) => (
    <div>{`Numbers of ${projectId}`}</div>
  ),
}));

import TopicPanel from "./TopicPanel";

const renderPanel = (
  overrides: Partial<React.ComponentProps<typeof TopicPanel>> = {},
) =>
  render(
    <TopicPanel
      id="topic-panel"
      topic={makeTopic({ born: "2026-10-20" })}
      trend={{ sharePoints: null, noChange: NO_CHANGE_REASON.tooYoung }}
      position={3}
      sort={TOPICS_SORT.volume}
      projectId="p1"
      windowFrom="2026-10-06"
      {...overrides}
    />,
  );

describe("TopicPanel", () => {
  it("shows the place in the current sort and the day the topic was created as chips", () => {
    renderPanel();
    expect(screen.getByText("#3 by volume")).toBeInTheDocument();
    expect(screen.getByText("Topic created Oct 20")).toBeInTheDocument();
  });

  it("shows the topic's numbers", () => {
    renderPanel();
    expect(screen.getByText("Numbers of p1")).toBeInTheDocument();
  });
});
