import { describeAmount, describeRatePer, unitName } from "./units";

describe("describeRatePer", () => {
  it("says what a rate is quoted per, the way a price list writes it", () => {
    expect(describeRatePer(1, "second")).toBe("second");
    expect(describeRatePer(1000, "request")).toBe("1K requests");
    expect(describeRatePer(1_000_000, "token")).toBe("1M tok");
    expect(describeRatePer(1, "token")).toBe("tok");
    expect(describeRatePer(2_000_000_000, "character")).toBe("2B characters");
    expect(describeRatePer(60, "second")).toBe("60 seconds");
    expect(describeRatePer(1500, "character")).toBe("1,500 characters");
  });

  it("reads a unit it doesn't know as its own name", () => {
    expect(describeRatePer(1, "pixel")).toBe("pixel");
    expect(unitName("pixel", 3)).toBe("pixel");
  });
});

describe("describeAmount", () => {
  it("counts the units a span carried", () => {
    expect(describeAmount(1, "image")).toBe("1 image");
    expect(describeAmount(8, "second")).toBe("8 seconds");
    expect(describeAmount(1200, "request")).toBe("1,200 requests");
  });
});
