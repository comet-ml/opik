import { describe, expect, it } from "vitest";
import { KpiMetric } from "@/api/projects/useProjectKpiCards";
import {
  formatErrorRate,
  getLastWeekInterval,
  getTopicKpis,
} from "./topicKpis";

type Period = {
  count?: number;
  errors?: number;
  duration?: number | null;
  cost?: number;
};

const makeStats = (current: Period, previous: Period): KpiMetric[] => {
  const metric = (
    type: KpiMetric["type"],
    key: keyof Period,
    fallback: number,
  ): KpiMetric => ({
    type,
    current_value: current[key] === undefined ? fallback : current[key],
    previous_value: previous[key] === undefined ? fallback : previous[key],
  });
  return [
    metric("count", "count", 100),
    metric("errors", "errors", 5),
    metric("avg_duration", "duration", 2000),
    metric("total_cost", "cost", 100),
  ];
};

const getKpis = (current: Period, previous: Period = {}, hasTrend = true) =>
  getTopicKpis(makeStats(current, previous), hasTrend);

describe("getLastWeekInterval", () => {
  it("is the 7 full UTC days before today", () => {
    expect(getLastWeekInterval("2026-11-04")).toEqual({
      intervalStart: "2026-10-28T00:00:00.000Z",
      intervalEnd: "2026-11-03T23:59:59.999Z",
    });
  });

  it("crosses a year", () => {
    expect(getLastWeekInterval("2027-01-03")).toEqual({
      intervalStart: "2026-12-27T00:00:00.000Z",
      intervalEnd: "2027-01-02T23:59:59.999Z",
    });
  });
});

describe("formatErrorRate", () => {
  it.each([
    [0, "0%"],
    [0.04, "<0.1%"],
    [0.1, "0.1%"],
    [12, "12%"],
    [12.345, "12.3%"],
    [99.96, "99.9%"],
    [100, "100%"],
  ])("shows %f as %s", (percent, text) => {
    expect(formatErrorRate(percent)).toBe(text);
  });
});

describe("getTopicKpis", () => {
  it("shows each value with its unit", () => {
    const kpis = getKpis({ errors: 18.81, duration: 8124.7, cost: 421 });
    expect(kpis.errors.value).toBe("18.8%");
    expect(kpis.avg_duration.value).toBe("8.1s");
    expect(kpis.avg_cost.value).toBe("$4.21");
  });

  it("changes the error rate in points, time and cost in percent", () => {
    const kpis = getKpis(
      { errors: 7.5, duration: 3000, cost: 50 },
      { errors: 5.1, duration: 2000, cost: 200 },
    );
    expect(kpis.errors.change).toEqual({ value: 2.4, text: "+2.4pp" });
    expect(kpis.avg_duration.change).toEqual({ value: 50, text: "+50%" });
    expect(kpis.avg_cost.change).toEqual({ value: -75, text: "−75%" });
  });

  it("divides the cost by the traces, so more traffic alone does not change it", () => {
    const kpis = getKpis({ count: 140, cost: 2.8 }, { count: 98, cost: 1.96 });
    expect(kpis.avg_cost).toEqual({
      value: "$0.02",
      change: { value: 0, text: "±0%" },
    });
  });

  it("shows a change below a cent, with the exact cost", () => {
    const kpis = getKpis({ cost: 0.6 }, { cost: 0.2 });
    expect(kpis.avg_cost).toEqual({
      value: "<$0.01",
      exactValue: "$0.006",
      change: { value: 200, text: "+200%" },
    });
  });

  it("has no change when both weeks show the same value", () => {
    const kpis = getKpis(
      { errors: 5.02, duration: 1804, cost: 100.1 },
      { errors: 5, duration: 1801, cost: 100 },
    );
    expect(kpis.errors.change?.text).toBe("±0pp");
    expect(kpis.avg_duration.change?.text).toBe("±0%");
    expect(kpis.avg_cost.change?.text).toBe("±0%");
  });

  it("has no values without traces in the last 7 days, though the API sends 0", () => {
    const kpis = getKpis({ count: 0, errors: 0, duration: null, cost: 0 });
    const none = { value: null, change: null };
    expect(kpis).toEqual({
      errors: none,
      avg_duration: none,
      avg_cost: none,
    });
  });

  it("has no values when the API sends no stats", () => {
    expect(getTopicKpis([], true).errors).toEqual({
      value: null,
      change: null,
    });
  });

  it("keeps an error rate of 0 as a value when there are traces", () => {
    expect(getKpis({ errors: 0 }, { errors: 0 }).errors).toEqual({
      value: "0%",
      change: { value: 0, text: "±0pp" },
    });
  });

  it("has no cost when the API sends 0, as for a model with no known price", () => {
    expect(getKpis({ cost: 0 }).avg_cost).toEqual({
      value: null,
      change: null,
    });
  });

  it("compares two weeks of 10 traces each", () => {
    const kpis = getKpis({ count: 10 }, { count: 10 });
    expect(kpis.errors.change).not.toBeNull();
    expect(kpis.avg_duration.change).not.toBeNull();
    expect(kpis.avg_cost.change).not.toBeNull();
  });

  it.each([
    [
      "no traces in the 7 days before",
      { count: 0, errors: 0, duration: null, cost: 0 },
      true,
    ],
    ["9 traces in the 7 days before", { count: 9 }, true],
    ["weeks that cannot be compared", {}, false],
  ])("shows values without a change with %s", (_, previous, hasTrend) => {
    const kpis = getKpis({}, previous, hasTrend);
    expect(kpis.errors).toEqual({ value: "5%", change: null });
    expect(kpis.avg_duration).toEqual({ value: "2s", change: null });
    expect(kpis.avg_cost).toEqual({ value: "$1.00", change: null });
  });

  it("shows values without a change with 9 traces in the last 7 days", () => {
    const kpis = getKpis({ count: 9, cost: 9 });
    expect(kpis.errors).toEqual({ value: "5%", change: null });
    expect(kpis.avg_duration).toEqual({ value: "2s", change: null });
    expect(kpis.avg_cost).toEqual({ value: "$1.00", change: null });
  });

  it("has no percentage for a rise from 0, or for a value missing the week before", () => {
    const kpis = getKpis({}, { duration: null, cost: 0 });
    expect(kpis.avg_duration.change).toBeNull();
    expect(kpis.avg_cost.change).toBeNull();
  });
});
