import { describe, expect, it } from "vitest";
import { formatCost, formatCostStat, formatExactCost } from "./money";

describe("formatExactCost", () => {
  it("shows tiny costs in full, never as <$0.01 or e-notation", () => {
    expect(formatExactCost(0.0000114)).toBe("$0.0000114");
    expect(formatExactCost(6e-7)).toBe("$0.0000006");
    expect(formatExactCost(90 * 0.12 * 1e-6)).toBe("$0.0000108");
  });

  it("keeps six significant digits and at least two decimals", () => {
    expect(formatExactCost(1.1)).toBe("$1.10");
    expect(formatExactCost(0.123456789)).toBe("$0.123457");
    expect(formatExactCost(1234.5678)).toBe("$1,234.57");
    expect(formatExactCost("0.0005")).toBe("$0.0005");
    expect(formatExactCost(0)).toBe("$0.00");
  });

  it("returns the fallback for a missing value", () => {
    expect(formatExactCost(undefined)).toBe("N/A");
    expect(formatExactCost(null, "")).toBe("");
    expect(formatExactCost("abc")).toBe("N/A");
  });
});

describe("formatCost", () => {
  it("rounds to cents instead of cutting the rest off", () => {
    expect(formatCost(0.7175)).toBe("$0.72");
    expect(formatCost(0.714)).toBe("$0.71");
    expect(formatCost(1.005)).toBe("$1.01");
    expect(formatCost(0.995)).toBe("$1.00");
  });

  it("always shows two decimals", () => {
    expect(formatCost(0.4)).toBe("$0.40");
    expect(formatCost(2)).toBe("$2.00");
    expect(formatCost("3300")).toBe("$3300.00");
  });

  it("tells a zero cost from a missing one", () => {
    expect(formatCost(0)).toBe("$0.00");
    expect(formatCost("0")).toBe("$0.00");
    expect(formatCost(0, { modifier: "full" })).toBe("$0");
    expect(formatCost(0, { modifier: "kFormat" })).toBe("$0");
    expect(formatCost(undefined)).toBe("N/A");
    expect(formatCost(null, { modifier: "full" })).toBe("N/A");
    expect(formatCost(undefined, { noValue: "$0" })).toBe("$0");
  });

  it("keeps the small-value and exact displays", () => {
    expect(formatCost(0.0099)).toBe("<$0.01");
    expect(formatCost(0.01)).toBe("$0.01");
    expect(formatCost(0.123456, { modifier: "full" })).toBe("$0.123456");
  });
});

describe("formatCostStat", () => {
  it("shows a zero total as missing, because the API sends 0 when nothing has a price", () => {
    expect(formatCostStat(0)).toBe("N/A");
    expect(formatCostStat(0, { modifier: "full" })).toBe("N/A");
    expect(formatCostStat(1.5)).toBe("$1.50");
  });
});
