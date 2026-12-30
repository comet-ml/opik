import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { Filter } from "@/types/filters";
import { TraceSummary } from "@/types/topics";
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

const summaries = vi.hoisted(() => ({
  current: {} as {
    data?: TraceSummary[];
    isLoading: boolean;
    failureCount: number;
  },
  traceIds: undefined as string[] | undefined,
}));

vi.mock("@/api/topics/useTraceSummaries", () => ({
  default: ({ traceIds }: { traceIds: string[] }) => {
    summaries.traceIds = traceIds;
    return summaries.current;
  },
}));

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "p1",
}));

vi.mock("@/lib/analytics/tracking", () => ({
  OpikEvent: {},
  trackEvent: vi.fn(),
}));

const rows = vi.hoisted(() => ({
  props: undefined as Record<string, unknown> | undefined,
}));

vi.mock("@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRows", () => ({
  default: (props: Record<string, unknown>) => {
    rows.props = props;
    return <div data-testid="rows" />;
  },
}));

import TopicSampleTraces from "./TopicSampleTraces";

const renderSample = (count = 1200) =>
  render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <TopicSampleTraces
        topic={makeTopic({ id: "t1", name: "Plan a garden layout", count })}
        projectId="p1"
        windowFrom="2026-10-06"
      />
    </QueryParamProvider>,
  );

const readParams = () => new URLSearchParams(window.location.search);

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
    summaries.current = { isLoading: false, failureCount: 0 };
    summaries.traceIds = undefined;
    window.history.replaceState({}, "", "/topics");
  });

  it("asks for the summaries of only the traces with no readable request, and hands them to the rows", () => {
    traces.current.data = {
      content: [
        { id: "readable", input: { question: "When do I plant tulips?" } },
        { id: "json", input: { page: 2, size: 10 } },
        { id: "empty" },
      ],
    };
    const loaded = [{ trace_id: "json", summary: "User opens page 2" }];
    summaries.current = { data: loaded, isLoading: false, failureCount: 0 };
    renderSample();

    expect(summaries.traceIds).toEqual(["json", "empty"]);
    expect(rows.props).toMatchObject({
      summaries: loaded,
      isSummariesLoading: false,
    });
  });

  it.each([
    ["loading during the first read", 0, true],
    ["not loading while a busy read is retried", 1, false],
  ])("hands the summaries to the rows as %s", (_, failureCount, expected) => {
    summaries.current = { isLoading: true, failureCount };
    renderSample();

    expect(rows.props).toMatchObject({ isSummariesLoading: expected });
  });

  it("opens the logs panel locked to the topic, with the sample's filter and the past 30 days", () => {
    // Left over from the last open, including a range picked in the panel.
    window.history.replaceState(
      {},
      "",
      "/topics?tls_search=key&tls_page=3&tls_time_range=past7days",
    );
    renderSample();
    fireEvent.click(
      screen.getByRole("button", { name: "View all 1,200 logs" }),
    );

    const params = readParams();
    expect(params.get("tls_open")).toBe("1");
    expect(params.get("tls_scopeLabel")).toBe("Plan a garden layout");
    expect(params.get("tls_time_range")).toBe("past30days");
    // Locked, so nothing lands in the editable filters.
    expect(params.get("tls_filters")).toBeNull();
    expect(params.get("tls_search")).toBeNull();
    expect(params.get("tls_page")).toBeNull();
    const scope = JSON.parse(params.get("tls_scope")!);
    expect(summary(scope)).toEqual([["topic_id", "=", "t1"]]);
    expect(summary(traces.params!.filters)).toEqual(summary(scope));
    expect(traces.params!.fromTime).toBe("2026-10-06T00:00:00Z");
  });
});
