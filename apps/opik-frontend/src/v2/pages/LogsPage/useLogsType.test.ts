import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import useThreadsStatistic from "@/api/traces/useThreadsStatistic";
import useLogsType from "./useLogsType";

let timeRange = "past24hours";

vi.mock("use-query-params", async (importOriginal) => ({
  ...(await importOriginal<typeof import("use-query-params")>()),
  useQueryParam: (key: string) => [
    key === "time_range" ? timeRange : undefined,
    vi.fn(),
  ],
}));
vi.mock("@/api/traces/useThreadsStatistic", () => ({
  default: vi.fn(() => ({ data: undefined, isError: false })),
}));

const requestedStart = () =>
  vi.mocked(useThreadsStatistic).mock.lastCall![0].fromTime;

describe("useLogsType", () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2024-01-15T14:30:00Z"));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("counts the threads again for another range, not because time passes", () => {
    const { rerender } = renderHook(() =>
      useLogsType({
        projectId: "project-1",
        dateRangeConfig: { defaultValue: "past24hours", storageKeySuffix: "" },
      }),
    );
    expect(requestedStart()).toBe("2024-01-14T14:00:00Z");

    vi.setSystemTime(new Date("2024-01-15T18:30:00Z"));
    rerender();
    expect(requestedStart()).toBe("2024-01-14T14:00:00Z");

    timeRange = "past3days";
    rerender();
    expect(requestedStart()).toBe("2024-01-13T00:00:00Z");
  });
});
