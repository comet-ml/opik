import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { Filter } from "@/types/filters";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";

type TracesQuery = {
  data?: { content: unknown[] };
  isPending: boolean;
  isError: boolean;
};

const traces = vi.hoisted(() => ({
  current: {} as TracesQuery,
  params: undefined as { filters: Filter[]; fromTime?: string } | undefined,
}));

vi.mock("@/api/traces/useTracesList", () => ({
  default: (params: { filters: Filter[]; fromTime?: string }) => {
    traces.params = params;
    return traces.current;
  },
}));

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
  OpikEvent: {},
  trackEvent: vi.fn(),
}));

vi.mock("@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRows", () => ({
  default: () => <div data-testid="rows" />,
}));

import TopicSampleTraces from "./TopicSampleTraces";

const renderSample = (count = 1200) =>
  render(
    <TopicSampleTraces
      topic={makeTopic({ id: "t1", count })}
      projectId="p1"
      windowFrom="2026-10-06"
    />,
  );

const summary = (filters: Filter[]) =>
  filters.map(({ field, operator, value }) => [field, operator, value]);

describe("TopicSampleTraces", () => {
  beforeEach(() => {
    traces.current = {
      data: { content: [] },
      isPending: false,
      isError: false,
    };
    traces.params = undefined;
  });

  it("links to the topic's traces in Logs, with the sample's filter and the past 30 days", () => {
    renderSample();
    const link = screen.getByText("View all 1,200 logs").closest("a")!;
    expect(link).toHaveAttribute(
      "data-to",
      "/$workspaceName/projects/$projectId/logs",
    );

    const search = JSON.parse(link.getAttribute("data-search")!);
    expect(search).toMatchObject({
      logsType: "traces",
      time_range: "past30days",
    });
    expect(summary(search.traces_filters)).toEqual([["topic_id", "=", "t1"]]);
    expect(summary(traces.params!.filters)).toEqual(
      summary(search.traces_filters),
    );
    expect(traces.params!.fromTime).toBe("2026-10-06T00:00:00Z");
  });
});
