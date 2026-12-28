import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { useIntervalConfig } from "./useIntervalConfig";

describe("useIntervalConfig", () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2024-01-15T14:30:00Z"));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("moves a ready-made range with the clock", () => {
    const { result, rerender } = renderHook(() =>
      useIntervalConfig("past24hours"),
    );
    expect(result.current.intervalStart).toBe("2024-01-14T14:00:00Z");

    vi.setSystemTime(new Date("2024-01-15T15:05:00Z"));
    rerender();

    expect(result.current.intervalStart).toBe("2024-01-14T15:00:00Z");
  });

  it("asks for picked days that end today only once", () => {
    const { result, rerender } = renderHook(() =>
      useIntervalConfig("2024-01-15,2024-01-15"),
    );
    const bounds = result.current;
    expect(bounds.intervalEnd).toBeDefined();

    vi.setSystemTime(new Date("2024-01-15T15:05:00Z"));
    rerender();

    expect(result.current).toEqual(bounds);
  });
});
