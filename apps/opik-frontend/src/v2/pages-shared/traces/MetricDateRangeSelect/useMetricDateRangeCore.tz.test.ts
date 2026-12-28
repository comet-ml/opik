import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { DateRangePreset, getRangePreset } from "@/shared/DateRangeSelect";
import { getDisabledDates } from "@/shared/DateRangeSelect/utils";
import { useMetricDateRangeCore } from "./useMetricDateRangeCore";

const setValue = vi.fn();

describe.each(["UTC", "Europe/Madrid", "Asia/Tokyo", "America/New_York"])(
  "a page left open overnight in %s",
  (timeZone) => {
    const openInTheEvening = (value: string) => {
      vi.setSystemTime(new Date("2024-01-15T14:30:00Z"));
      return renderHook(() => useMetricDateRangeCore({ value, setValue }));
    };

    beforeEach(() => {
      process.env.TZ = timeZone;
      vi.useFakeTimers({ toFake: ["Date"] });
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it.each<[DateRangePreset, string]>([
      ["past24hours", "2024-01-15T14:00:00Z"],
      ["past3days", "2024-01-14T00:00:00Z"],
      ["past7days", "2024-01-10T00:00:00Z"],
      ["past30days", "2023-12-18T00:00:00Z"],
      ["past60days", "2023-11-18T00:00:00Z"],
    ])("moves %s to the new day and keeps its name", (preset, start) => {
      const { result, rerender } = openInTheEvening(preset);

      vi.setSystemTime(new Date("2024-01-16T14:45:00Z"));
      rerender();

      expect(result.current.intervalStart).toBe(start);
      expect(result.current.intervalEnd).toBeUndefined();
      expect(getRangePreset(result.current.dateRange)).toBe(preset);
    });

    it("lets the calendar pick the new day, and no later one", () => {
      const { result, rerender } = openInTheEvening("past30days");
      const isDisabled = (day: number) =>
        getDisabledDates(result.current.minDate, result.current.maxDate)!(
          new Date(2024, 0, day),
        );

      expect([15, 16].map(isDisabled)).toEqual([false, true]);

      vi.setSystemTime(new Date("2024-01-16T14:45:00Z"));
      rerender();

      expect([16, 17].map(isDisabled)).toEqual([false, true]);
    });

    it.each(["2024-01-14,2024-01-15", "2024-01-15,2024-01-15"])(
      "keeps the bounds of the picked days %s",
      (value) => {
        const { result, rerender } = openInTheEvening(value);
        const { dateRange, intervalStart, intervalEnd } = result.current;

        vi.setSystemTime(new Date("2024-01-16T14:45:00Z"));
        rerender();

        expect(result.current).toMatchObject({
          dateRange,
          intervalStart,
          intervalEnd,
        });
      },
    );

    it("moves past24hours once an hour, not on every redraw", () => {
      const { result, rerender } = openInTheEvening("past24hours");
      const { dateRange } = result.current;
      const startAt = (now: string) => {
        vi.setSystemTime(new Date(now));
        rerender();
        return result.current.intervalStart;
      };

      expect(startAt("2024-01-15T14:45:00Z")).toBe("2024-01-14T14:00:00Z");
      expect(result.current.dateRange).toBe(dateRange);
      expect(startAt("2024-01-15T15:05:00Z")).toBe("2024-01-14T15:00:00Z");
    });
  },
);
