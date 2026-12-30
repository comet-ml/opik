import { describe, expect, it } from "vitest";

import { getErrorDeviationCopy } from "@/shared/DataTableCells/ErrorsCountCell";

const error = (deviation: number, deviation_percentage: number) => ({
  count: 10,
  deviation,
  deviation_percentage,
});

// deviation_percentage arrives signed from the backend: the copy adds a sign
// only to increases, so a decrease never reads "--25%".
describe("getErrorDeviationCopy", () => {
  it("shows a decrease with a single minus sign", () => {
    expect(getErrorDeviationCopy(error(3, -25))).toBe("(-25% since last week)");
  });

  it("shows an increase with a plus sign", () => {
    expect(getErrorDeviationCopy(error(5, 25))).toBe("(+25% since last week)");
  });

  it("shows no change at 0%", () => {
    expect(getErrorDeviationCopy(error(4, 0))).toBe(
      "(No change since last week)",
    );
  });

  it("shows no new errors when there are none this week", () => {
    expect(getErrorDeviationCopy(error(0, -100))).toBe(
      "(No new errors this week)",
    );
  });
});
