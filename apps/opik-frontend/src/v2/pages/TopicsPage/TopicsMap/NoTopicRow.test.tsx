import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { trackEvent } from "@/lib/analytics/tracking";

vi.mock("@/lib/analytics/tracking", () => ({
  OpikEvent: { TOPICS_VIEW_ALL_LOGS_CLICKED: "topics_view_all_logs_clicked" },
  trackEvent: vi.fn(),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "p1",
}));

import NoTopicRow from "./NoTopicRow";

const NO_TOPIC_ID = "00000000-0000-0000-0000-000000000000";

const renderRow = (
  overrides: Partial<React.ComponentProps<typeof NoTopicRow>> = {},
) =>
  render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <NoTopicRow
        count={240}
        totalTraces={2000}
        topicCount={10}
        {...overrides}
      />
    </QueryParamProvider>,
  );

const readParams = () => new URLSearchParams(window.location.search);

describe("NoTopicRow", () => {
  beforeEach(() => window.history.replaceState({}, "", "/topics"));

  it("says how many traces fit none of the topics, with their share", () => {
    const { container } = renderRow();
    expect(container).toHaveTextContent(
      "There are 240 traces (12% share) that don’t fit any of the 10 topics.View logs",
    );
  });

  it("opens the logs panel on the past 30 days, locked to traces with no topic as Other", () => {
    renderRow();
    fireEvent.click(screen.getByRole("button", { name: "View logs" }));

    const params = readParams();
    expect(params.get("tls_open")).toBe("1");
    expect(params.get("tls_scopeLabel")).toBe("Other");
    expect(params.get("tls_time_range")).toBe("past30days");
    expect(params.get("tls_filters")).toBeNull();
    expect(JSON.parse(params.get("tls_scope")!)).toMatchObject([
      { field: "topic_id", operator: "=", value: NO_TOPIC_ID },
    ]);
    expect(trackEvent).toHaveBeenCalledWith("topics_view_all_logs_clicked", {
      project_id: "p1",
      topic_id: NO_TOPIC_ID,
      source: "other",
    });
  });
});
