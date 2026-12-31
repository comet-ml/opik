import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { KpiCardResponse } from "@/api/projects/useProjectKpiCards";
import { Filter } from "@/types/filters";
import { LOGS_SOURCE } from "@/types/traces";
import { TooltipProvider } from "@/ui/tooltip";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  NO_CHANGE_REASON,
  TopicTrend,
} from "@/v2/pages/TopicsPage/helpers/trend";

type KpiParams = {
  projectId: string;
  entityType: string;
  filters: Filter[];
  intervalStart: string;
  intervalEnd: string;
  logsSource: LOGS_SOURCE;
};

const kpis = vi.hoisted(() => ({
  current: {} as { data?: KpiCardResponse; isError: boolean },
  params: undefined as KpiParams | undefined,
  refetch: vi.fn(),
}));

vi.mock("@/api/projects/useProjectKpiCards", () => ({
  default: (params: KpiParams) => {
    kpis.params = params;
    return { ...kpis.current, refetch: kpis.refetch };
  },
}));

import TopicKpis from "./TopicKpis";

const DATA: KpiCardResponse = {
  stats: [
    { type: "count", current_value: 60, previous_value: 50 },
    { type: "errors", current_value: 12.5, previous_value: 2.5 },
    { type: "avg_duration", current_value: 1500, previous_value: 2000 },
    { type: "total_cost", current_value: 2.4, previous_value: 2 },
  ],
};

const COMPARABLE: TopicTrend = { sharePoints: 3, noChange: null };

const renderKpis = (trend: TopicTrend = COMPARABLE) =>
  render(
    <TooltipProvider>
      <TopicKpis topic={makeTopic({ id: "t1" })} trend={trend} projectId="p1" />
    </TooltipProvider>,
  );

const getColumn = (title: string) => screen.getByText(title).closest("div")!;

describe("TopicKpis", () => {
  beforeEach(() => {
    kpis.current = { data: DATA, isError: false };
    kpis.params = undefined;
    kpis.refetch.mockClear();
  });

  it("reads the topic's traces of the last 7 full days, from the logs link's source", () => {
    renderKpis();
    const { filters, ...params } = kpis.params!;
    expect(
      filters.map(({ field, operator, value }) => [field, operator, value]),
    ).toEqual([["topic_id", "=", "t1"]]);
    // The fixture's series ends on Nov 04, today.
    expect(params).toEqual({
      projectId: "p1",
      entityType: "traces",
      intervalStart: "2026-10-28T00:00:00.000Z",
      intervalEnd: "2026-11-03T23:59:59.999Z",
      logsSource: LOGS_SOURCE.sdk,
    });
  });

  it("shows the window and each number with its change, not the trace count", () => {
    renderKpis();
    expect(
      screen.getByText("Last 7 full days vs the 7 days before"),
    ).toBeInTheDocument();
    expect(getColumn("Technical errors")).toHaveTextContent(/12\.5%\+10pp$/);
    expect(getColumn("Avg duration")).toHaveTextContent(/1\.5s−25%$/);
    expect(getColumn("Avg cost")).toHaveTextContent(/\$0\.04±0%$/);
    expect(screen.queryByText("60")).not.toBeInTheDocument();
  });

  it("marks a rise and a fall with different arrows, so color is not the only sign", () => {
    renderKpis();
    const getIcon = (title: string) => getColumn(title).querySelector("svg");
    expect(getIcon("Technical errors")).toHaveClass(
      "lucide-trending-up",
      "text-[var(--color-red)]",
    );
    expect(getIcon("Avg duration")).toHaveClass(
      "lucide-trending-down",
      "text-[var(--color-green-bright)]",
    );
    expect(getIcon("Avg cost")).toHaveClass("lucide-move-right");
  });

  it("shows no change when the panel cannot compare the weeks", () => {
    renderKpis({ sharePoints: null, noChange: NO_CHANGE_REASON.tooYoung });
    expect(getColumn("Technical errors")).toHaveTextContent(/12\.5%$/);
  });

  it("gives the keyboard the exact cost when the shown one hides digits", () => {
    kpis.current.data = {
      stats: [
        { type: "count", current_value: 60, previous_value: 50 },
        { type: "total_cost", current_value: 0.36, previous_value: 0.1 },
      ],
    };
    renderKpis();
    const cost = screen.getByText("<$0.01");
    expect(cost).toHaveAttribute("tabindex", "0");
    expect(cost).toHaveAttribute("aria-description", "$0.006");
    expect(screen.getAllByText("N/A")[0]).not.toHaveAttribute("tabindex");
  });

  it("shows N/A for each number without traces in the window", () => {
    kpis.current.data = {
      stats: [
        { type: "count", current_value: 0, previous_value: 50 },
        { type: "errors", current_value: 0, previous_value: 2.5 },
        { type: "avg_duration", current_value: null, previous_value: 2000 },
        { type: "total_cost", current_value: 0, previous_value: 2 },
      ],
    };
    renderKpis();
    expect(screen.getAllByText("N/A")).toHaveLength(3);
  });

  it("keeps the labels and shows no values while loading", () => {
    kpis.current = { isError: false };
    renderKpis();
    expect(getColumn("Technical errors")).toHaveTextContent(
      /^Technical errors$/,
    );
    expect(screen.queryByText("N/A")).not.toBeInTheDocument();
  });

  it("says what failed and reads again on Try again", () => {
    kpis.current = { isError: true };
    renderKpis();
    expect(
      screen.getByText("Couldn't load technical errors, duration and cost."),
    ).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(kpis.refetch).toHaveBeenCalledTimes(1);
  });

  it("keeps the loaded numbers when a later read fails", () => {
    kpis.current = { data: DATA, isError: true };
    renderKpis();
    expect(getColumn("Technical errors")).toHaveTextContent("12.5%");
  });
});
