import React from "react";
import { describe, expect, it } from "vitest";
import { render } from "@testing-library/react";
import {
  formatOccurrenceYTick,
  renderOccurrenceTooltipHeader,
  renderOccurrenceXTick,
} from "./OccurrenceChartParts";

const headerOf = (day: string, todayDay?: string) =>
  render(
    renderOccurrenceTooltipHeader({
      payload: [{ payload: { day } }],
      todayDay,
    }),
  ).container.textContent;

const tickOf = (value: string, todayDay?: string) =>
  render(<svg>{renderOccurrenceXTick({ payload: { value }, todayDay })}</svg>)
    .container.textContent;

describe("OccurrenceChartParts", () => {
  it("names a full day by its date and today's point as today, so far", () => {
    expect(headerOf("2026-11-03")).toBe("Nov 03");
    expect(headerOf("2026-11-04", "2026-11-04")).toBe("Today, so far");
  });

  it("labels the tick of today's point as today, so far", () => {
    expect(tickOf("2026-11-03")).toBe("Nov 03");
    expect(tickOf("2026-11-04", "2026-11-04")).toBe("Today, so far");
  });

  it("labels the y-axis with whole trace counts only", () => {
    expect([0, 0.25, 0.5, 0.75, 1].map(formatOccurrenceYTick)).toEqual([
      "0",
      "",
      "",
      "",
      "1",
    ]);
    expect(formatOccurrenceYTick(1500)).toBe("1,500");
  });
});
