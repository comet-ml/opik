import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { LOGS_TYPE } from "@/constants/traces";
import { STATISTIC_AGGREGATION_TYPE } from "@/types/shared";

const get = vi.fn();

vi.mock("@/api/api", () => ({
  default: { get: (...args: unknown[]) => get(...args) },
  TRACES_REST_ENDPOINT: "/v1/private/traces/",
}));
vi.mock("use-query-params", async (importOriginal) => ({
  ...(await importOriginal<typeof import("use-query-params")>()),
  useQueryParam: () => [undefined, vi.fn()],
}));

import useLogsType from "./useLogsType";

const threadsStats = (value: number) => ({
  data: {
    stats: [
      { name: "thread_count", type: STATISTIC_AGGREGATION_TYPE.COUNT, value },
    ],
  },
});

const renderLogsType = async () => {
  const queryClient = new QueryClient();
  const hook = renderHook(
    ({ projectId }) =>
      useLogsType({
        projectId,
        dateRangeConfig: { defaultValue: "past7days", storageKeySuffix: "" },
      }),
    {
      initialProps: { projectId: "project-1" },
      wrapper: ({ children }: { children: React.ReactNode }) => (
        <QueryClientProvider client={queryClient}>
          {children}
        </QueryClientProvider>
      ),
    },
  );
  await waitFor(() =>
    expect(hook.result.current.needsDefaultResolution).toBe(false),
  );
  // The next count never arrives, so the hook stays in its loading state.
  get.mockReturnValue(new Promise(() => {}));
  return hook;
};

describe("useLogsType", () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ["Date"],
      now: new Date("2026-12-27T12:00:00Z"),
    });
    get.mockReset().mockResolvedValue(threadsStats(3));
  });
  afterEach(() => vi.useRealTimers());

  it("keeps the open tab while the threads of the new day are counted", async () => {
    const { result, rerender } = await renderLogsType();

    vi.setSystemTime(new Date("2026-12-28T12:00:00Z"));
    rerender({ projectId: "project-1" });

    expect(get.mock.calls.map(([, { params }]) => params.from_time)).toEqual([
      "2026-12-21T00:00:00Z",
      "2026-12-22T00:00:00Z",
    ]);
    expect(result.current.needsDefaultResolution).toBe(false);
    expect(result.current.logsType).toBe(LOGS_TYPE.threads);
  });

  it("does not pick the tab of another project from the previous count", async () => {
    const { result, rerender } = await renderLogsType();

    rerender({ projectId: "project-2" });

    expect(result.current.needsDefaultResolution).toBe(true);
  });
});
