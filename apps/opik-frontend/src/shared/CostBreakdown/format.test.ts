import { describe, expect, it } from "vitest";
import { formatPrice, formatShare, typeTagVariantOf } from "./format";

describe("formatPrice", () => {
  it("groups thousands and keeps two to four decimals from $1 up", () => {
    expect(formatPrice("3200")).toBe("$3,200.00");
    expect(formatPrice("1250000.5")).toBe("$1,250,000.50");
    expect(formatPrice("1.25")).toBe("$1.25");
    expect(formatPrice("3.375")).toBe("$3.375");
    expect(formatPrice("1.23456")).toBe("$1.2346");
  });

  it("keeps three to four decimals below $1 and two significant digits below $0.001", () => {
    expect(formatPrice("0.15")).toBe("$0.150");
    expect(formatPrice("0.0375")).toBe("$0.0375");
    expect(formatPrice("0.114285714286")).toBe("$0.1143");
    expect(formatPrice("0")).toBe("$0.000");
    expect(formatPrice("0.00012")).toBe("$0.00012");
  });

  it("writes a price below $0.001 as plain decimals, not in exponent form", () => {
    expect(formatPrice("0.0000005")).toBe("$0.0000005");
    expect(formatPrice("0.00012")).toBe("$0.00012");
  });

  it("returns nothing for a missing price", () => {
    expect(formatPrice(undefined)).toBeUndefined();
    expect(formatPrice("")).toBeUndefined();
  });
});

describe("formatShare", () => {
  it("rounds a share to a whole percent", () => {
    expect(formatShare(1)).toBe("100%");
    expect(formatShare(0.5)).toBe("50%");
    expect(formatShare(0.256)).toBe("26%");
    expect(formatShare(0.01)).toBe("1%");
  });

  it("shows a share under 1% as <1% rather than rounding it to 0% or 1%", () => {
    expect(formatShare(0.004)).toBe("<1%");
    expect(formatShare(0.0099)).toBe("<1%");
  });

  it("returns nothing for an empty, negative or impossible share", () => {
    expect(formatShare(0)).toBe("");
    expect(formatShare(-0.2)).toBe("");
    expect(formatShare(Number.NaN)).toBe("");
    expect(formatShare(1 / 0)).toBe("");
  });
});

describe("typeTagVariantOf", () => {
  it("colours a built-in price apart from anything the organization saved, and a type a newer backend adds like a default", () => {
    expect(
      ["default", "override", "custom", "alias", "shared"].map(
        typeTagVariantOf,
      ),
    ).toEqual(["gray", "yellow", "yellow", "yellow", "gray"]);
  });
});
