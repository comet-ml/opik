import { describe, expect, it } from "vitest";
import { getBuildStep } from "./buildSteps";

describe("getBuildStep", () => {
  it.each([
    [0, 0, 6_000],
    [6_000, 1, 300_000],
    [306_000, 2, 300_000],
    [1_800_000, 3, undefined],
  ])("at %i ms is on step %i", (elapsed, step, msToNext) => {
    expect(getBuildStep(elapsed)).toEqual({ step, msToNext });
  });
});
