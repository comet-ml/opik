import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";

// The link's target as attributes, to check what Logs opens.
vi.mock("@tanstack/react-router", () => ({
  Link: ({
    to,
    search,
    children,
  }: {
    to: string;
    search: object;
    children: React.ReactNode;
  }) => (
    <a data-to={to} data-search={JSON.stringify(search)}>
      {children}
    </a>
  ),
}));

vi.mock("@/lib/analytics/tracking", () => ({
  OpikEvent: { TOPICS_VIEW_ALL_LOGS_CLICKED: "topics_view_all_logs_clicked" },
  trackEvent: vi.fn(),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "p1",
  useActiveWorkspaceName: () => "ws",
}));

import NoTopicRow from "./NoTopicRow";

const NO_TOPIC_ID = "00000000-0000-0000-0000-000000000000";

const renderRow = (
  overrides: Partial<React.ComponentProps<typeof NoTopicRow>> = {},
) =>
  render(
    <NoTopicRow
      count={240}
      totalTraces={2000}
      topicCount={10}
      {...overrides}
    />,
  );

describe("NoTopicRow", () => {
  it("says how many traces fit none of the topics, with their share", () => {
    const { container } = renderRow();
    expect(container).toHaveTextContent(
      "There are 240 traces (12% share) that don’t fit any of the 10 topics.View logs",
    );
  });

  it("opens Logs on the past 30 days, filtered to traces with no topic", () => {
    renderRow();
    const link = screen.getByText("View logs").closest("a")!;
    expect(link).toHaveAttribute(
      "data-to",
      "/$workspaceName/projects/$projectId/logs",
    );
    const search = JSON.parse(link.getAttribute("data-search")!);
    expect(search).toMatchObject({
      logsType: "traces",
      time_range: "past30days",
    });
    expect(search.traces_filters).toMatchObject([
      { field: "topic_id", operator: "=", value: NO_TOPIC_ID },
    ]);
  });
});
