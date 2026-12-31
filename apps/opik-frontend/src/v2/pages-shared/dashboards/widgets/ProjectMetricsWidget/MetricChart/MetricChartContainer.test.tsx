import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";

import useMetricData from "@/api/projects/useMetricData";
import {
  INTERVAL_TYPE,
  METRIC_NAME_TYPE,
} from "@/api/projects/useProjectMetric";
import { CHART_TYPE } from "@/constants/chart";
import { TransformedData } from "@/types/projects";
import MetricChartContainer from "./MetricChartContainer";

vi.mock("@/api/projects/useMetricData", () => ({ default: vi.fn() }));

// happy-dom has no layout, so recharts draws nothing: show the points the chart receives.
vi.mock("./MetricLineChart", () => ({
  default: ({ data }: { data: TransformedData[] }) => (
    <div data-testid="chart">{JSON.stringify(data)}</div>
  ),
}));

const DAY_1 = "2026-12-01T00:00:00Z";
const DAY_2 = "2026-12-02T00:00:00Z";

const renderChart = (
  metricName: METRIC_NAME_TYPE,
  values: (number | null)[],
) => {
  vi.mocked(useMetricData).mockReturnValue({
    data: {
      results: [
        {
          name: "series",
          data: [DAY_1, DAY_2].map((time, i) => ({ time, value: values[i] })),
        },
      ],
    },
    isPending: false,
  } as ReturnType<typeof useMetricData>);

  render(
    <MetricChartContainer
      chartId="chart"
      name="Chart"
      description=""
      chartType={CHART_TYPE.line}
      projectId="project-1"
      metricName={metricName}
      interval={INTERVAL_TYPE.DAILY}
      intervalStart={DAY_1}
      intervalEnd={DAY_2}
      chartOnly
    />,
  );
};

const SCORE_METRICS = [
  METRIC_NAME_TYPE.FEEDBACK_SCORES,
  METRIC_NAME_TYPE.SPAN_FEEDBACK_SCORES,
  METRIC_NAME_TYPE.THREAD_FEEDBACK_SCORES,
];

describe("MetricChartContainer", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it.each(SCORE_METRICS)(
    "draws %s when every score is 0, and keeps the empty day empty",
    (metricName) => {
      renderChart(metricName, [0, null]);

      expect(JSON.parse(screen.getByTestId("chart").textContent!)).toEqual([
        { time: DAY_1, series: 0 },
        { time: DAY_2, series: null },
      ]);
    },
  );

  it.each(SCORE_METRICS)(
    "shows the empty state for %s without scores",
    (metricName) => {
      renderChart(metricName, [null, null]);

      expect(screen.getByText("No data to show")).toBeInTheDocument();
    },
  );

  it.each([
    METRIC_NAME_TYPE.TRACE_COUNT,
    METRIC_NAME_TYPE.COST,
    METRIC_NAME_TYPE.TOKEN_USAGE,
  ])("shows the empty state for %s when every value is 0", (metricName) => {
    renderChart(metricName, [0, 0]);

    expect(screen.getByText("No data to show")).toBeInTheDocument();
  });
});
