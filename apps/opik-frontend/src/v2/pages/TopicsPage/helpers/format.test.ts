import { describe, expect, it } from "vitest";
import { NO_CHANGE_REASON, TopicTrend } from "./trend";
import { formatPoints, formatTileChange } from "./format";

// A trend whose share changed by these points; null for no change.
const trendWith = (sharePoints: number | null): TopicTrend => ({
  sharePoints,
  noChange: sharePoints === null ? NO_CHANGE_REASON.tooYoung : null,
});

describe("formatPoints", () => {
  it.each([
    [12.4, "+12pp"],
    [-3.6, "−4pp"],
    [0.4, "±0pp"],
    [-0.4, "±0pp"],
    [0, "±0pp"],
  ])("%f points is %s", (points, text) => {
    expect(formatPoints(points)).toBe(text);
  });
});

describe("formatTileChange", () => {
  it.each([
    [12.4, "↑12pp"],
    [-7.6, "↓8pp"],
    [5.5, "↑6pp"],
  ])("shows %f points as %s", (points, text) => {
    expect(formatTileChange(trendWith(points))).toBe(text);
  });

  it.each([5.4, -5, 0])(
    "hides a change of %f points: 5 or less in whole points",
    (points) => {
      expect(formatTileChange(trendWith(points))).toBeNull();
    },
  );
});
