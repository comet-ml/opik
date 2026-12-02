import { describe, expect, it } from "vitest";
import {
  toChartOccurrencePoints,
  toOccurrencePoints,
  toSeriesValues,
} from "./series";

const series = [
  { day: "2026-11-01", count: 0 },
  { day: "2026-11-02", count: 5 },
  { day: "2026-11-03", count: 7 },
  { day: "2026-11-04", count: 2 },
];

describe("toSeriesValues", () => {
  it("turns days before labelled_from into gaps and keeps real zeros", () => {
    expect(toSeriesValues(series, "2026-11-02")).toEqual([null, 5, 7, 2]);
    expect(toSeriesValues(series)).toEqual([0, 5, 7, 2]);
  });
});

describe("toOccurrencePoints", () => {
  it("drops today and keeps the gaps", () => {
    expect(toOccurrencePoints(series, "2026-11-02")).toEqual([
      { day: "2026-11-01", traces: null },
      { day: "2026-11-02", traces: 5 },
      { day: "2026-11-03", traces: 7 },
    ]);
  });
});

describe("toChartOccurrencePoints", () => {
  it("starts at the first labelled day and draws one day as a flat line", () => {
    expect(toChartOccurrencePoints(series, "2026-11-02")).toEqual([
      { day: "2026-11-02", traces: 5 },
      { day: "2026-11-03", traces: 7 },
    ]);
    expect(toChartOccurrencePoints(series, "2026-11-03")).toEqual([
      { day: "2026-11-03", traces: 7 },
      { day: "2026-11-03", traces: 7 },
    ]);
  });
});
