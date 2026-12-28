import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DateRangePreset } from "@/shared/DateRangeSelect";
import {
  calculateIntervalConfig,
  getMetricsDateLimits,
  parseDateFromState,
  parseDateRangeFromState,
} from "./utils";

// The name ends in .tz.test.ts because only that Vitest project can change the time zone.
describe.each([
  ["UTC", 0],
  ["Europe/Madrid", 1],
  ["Asia/Tokyo", 9],
  ["America/New_York", -5],
])("date ranges in %s", (timeZone, offsetHours) => {
  beforeEach(() => {
    process.env.TZ = timeZone;
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2024-01-15T14:30:00Z"));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("runs in that time zone", () => {
    expect(new Date(2024, 0, 1).getTimezoneOffset() + offsetHours * 60).toBe(0);
  });

  it("accepts the oldest day the calendar offers", () => {
    const { minDate, maxDate } = getMetricsDateLimits();

    expect(
      parseDateRangeFromState("2023-01-15,2023-01-20", minDate, maxDate),
    ).toEqual({
      from: parseDateFromState("2023-01-15"),
      to: parseDateFromState("2023-01-20"),
    });
  });

  describe("ready-made ranges", () => {
    it.each<[DateRangePreset, string | undefined]>([
      ["past24hours", "2024-01-14T14:00:00Z"],
      ["past3days", "2024-01-13T00:00:00Z"],
      ["past7days", "2024-01-09T00:00:00Z"],
      ["past30days", "2023-12-17T00:00:00Z"],
      ["past60days", "2023-11-17T00:00:00Z"],
      ["alltime", undefined],
    ])("starts %s at %s and has no end", (preset, intervalStart) => {
      expect(calculateIntervalConfig(preset)).toMatchObject({
        intervalStart,
        intervalEnd: undefined,
      });
    });

    it.each(["", "7d", "toString", "2024-01-10", "nope,2024-01-10"])(
      "opens the default range for the unknown value '%s'",
      (value) => {
        expect(calculateIntervalConfig(value)).toEqual(
          calculateIntervalConfig("past30days"),
        );
      },
    );
  });
});
