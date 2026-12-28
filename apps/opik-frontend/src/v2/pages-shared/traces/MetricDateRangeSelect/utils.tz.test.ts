import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  DateRangePreset,
  DateRangeValue,
  getRangePreset,
} from "@/shared/DateRangeSelect";
import { customDayClick } from "@/shared/DateRangeSelect/utils";
import {
  calculateIntervalConfig,
  calculateIntervalStartAndEnd,
  serializeDateRange,
} from "./utils";

// The name ends in .tz.test.ts because only that Vitest project can change the time zone.
describe.each([
  ["UTC", 0],
  ["Europe/Madrid", 1],
  ["Asia/Tokyo", 9],
  ["America/New_York", -5],
])("date ranges in %s", (timeZone, offsetHours) => {
  // A day as the calendar hands it over: midnight in the browser's own time zone.
  const calendarDay = (day: number) => new Date(2024, 0, day);

  const pickDays = (from: number, to: number): DateRangeValue => {
    let picked: DateRangeValue | undefined;
    const first = customDayClick(undefined, calendarDay(from), vi.fn());
    customDayClick(first, calendarDay(to), (range) => (picked = range));
    return picked!;
  };

  beforeEach(() => {
    process.env.TZ = timeZone;
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2024-01-15T14:30:00Z"));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("runs in that time zone", () => {
    expect(calendarDay(1).getTimezoneOffset() + offsetHours * 60).toBe(0);
  });

  describe("picked days", () => {
    it.each([
      ["one past day", 10, 10, "2024-01-10", "2024-01-10"],
      ["two past days", 9, 10, "2024-01-09", "2024-01-10"],
      ["a past week", 3, 9, "2024-01-03", "2024-01-09"],
    ])("covers %s in full", (_, from, to, firstDay, lastDay) => {
      const bounds = {
        intervalStart: `${firstDay}T00:00:00Z`,
        intervalEnd: `${lastDay}T23:59:59Z`,
      };
      const range = pickDays(from, to);

      expect(calculateIntervalStartAndEnd(range)).toEqual(bounds);
      expect(calculateIntervalConfig(serializeDateRange(range))).toMatchObject(
        bounds,
      );
    });

    it.each([
      ["today alone", 15, "2024-01-15"],
      ["yesterday and today", 14, "2024-01-14"],
      ["three days", 13, "2024-01-13"],
    ])(
      "starts %s on the first day and stays open for new data",
      (_, from, firstDay) => {
        const range = pickDays(from, 15);

        expect(serializeDateRange(range)).toBe(`${firstDay},2024-01-15`);
        expect(getRangePreset(range)).toBeNull();
        expect(
          calculateIntervalConfig(serializeDateRange(range)),
        ).toMatchObject({
          intervalStart: `${firstDay}T00:00:00Z`,
          intervalEnd: undefined,
        });
      },
    );

    it("covers the day the clocks change in full", () => {
      vi.setSystemTime(new Date("2024-06-15T14:30:00Z"));

      expect(calculateIntervalConfig("2024-03-31,2024-03-31")).toMatchObject({
        intervalStart: "2024-03-31T00:00:00Z",
        intervalEnd: "2024-03-31T23:59:59Z",
      });
    });

    // At 23:30 UTC the next day has begun in Madrid and Tokyo; at 00:30 UTC New York is still on the day before.
    it.each([
      ["2024-01-15T23:30:00Z", "2024-01-15", "2024-01-16", "2024-01-17"],
      ["2024-01-16T00:30:00Z", "2024-01-16", "2024-01-17", "2024-01-18"],
    ])("takes today from UTC at %s", (now, today, tomorrow, dayAfter) => {
      vi.setSystemTime(new Date(now));

      expect(calculateIntervalConfig(`${today},${today}`)).toMatchObject({
        intervalStart: `${today}T00:00:00Z`,
        intervalEnd: undefined,
      });
      // Saved links can name the next day: it is already today further east.
      expect(calculateIntervalConfig(`2024-01-10,${tomorrow}`)).toMatchObject({
        intervalStart: "2024-01-10T00:00:00Z",
        intervalEnd: undefined,
      });
      expect(calculateIntervalConfig(`${tomorrow},${tomorrow}`)).toMatchObject({
        intervalStart: `${tomorrow}T00:00:00Z`,
        intervalEnd: `${tomorrow}T23:59:59Z`,
      });
      expect(calculateIntervalConfig(`${dayAfter},${dayAfter}`)).toEqual(
        calculateIntervalConfig("past30days"),
      );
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
