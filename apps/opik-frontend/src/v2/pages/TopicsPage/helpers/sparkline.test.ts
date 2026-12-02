import { describe, expect, it } from "vitest";
import { getSparklinePaths } from "./sparkline";

describe("getSparklinePaths", () => {
  it("starts at the first labelled day and spans the full width", () => {
    expect(getSparklinePaths([null, null, 2, 0, 4], 30, 10)).toEqual({
      line: "M0 5 L15 10 L30 0",
      area: "M0 5 L15 10 L30 0 L30 10 L0 10 Z",
    });
  });

  it("draws one labelled day as a flat line", () => {
    expect(getSparklinePaths([null, 3], 30, 10).line).toBe("M0 0 L30 0");
  });
});
