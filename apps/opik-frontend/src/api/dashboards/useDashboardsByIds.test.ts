import React from "react";
import { afterEach, describe, it, expect, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import {
  QueryClient,
  QueryClientProvider,
  QueryFunctionContext,
} from "@tanstack/react-query";
import api from "@/api/api";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";
import useDashboardsByIds, { getDashboardsByIds } from "./useDashboardsByIds";

afterEach(() => {
  vi.restoreAllMocks();
});

describe("getDashboardsByIds", () => {
  it(`asks for at most ${MAX_DASHBOARD_PINS} ids`, async () => {
    const get = vi
      .spyOn(api, "get")
      .mockResolvedValue({ data: { content: [] } });
    const ids = Array.from(
      { length: MAX_DASHBOARD_PINS + 10 },
      (_, i) => `d${i}`,
    );

    await getDashboardsByIds({} as QueryFunctionContext, "ws", ids);

    const params = get.mock.calls[0][1]!.params as {
      dashboard_ids: string;
      size: number;
    };
    expect(JSON.parse(params.dashboard_ids)).toEqual(
      ids.slice(0, MAX_DASHBOARD_PINS),
    );
    expect(params.size).toBe(MAX_DASHBOARD_PINS);
  });
});

describe("useDashboardsByIds", () => {
  it("keeps the pinned dashboards while a changed pin list loads", async () => {
    let resolveSecond: (value: unknown) => void = () => {};
    vi.spyOn(api, "get")
      .mockResolvedValueOnce({ data: { content: [{ id: "a", name: "A" }] } })
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveSecond = resolve;
          }),
      );
    const client = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const { result, rerender } = renderHook(
      ({ ids }: { ids: string[] }) => useDashboardsByIds(ids),
      {
        initialProps: { ids: ["a"] },
        wrapper: ({ children }) =>
          React.createElement(QueryClientProvider, { client }, children),
      },
    );
    await waitFor(() => expect(result.current).toHaveLength(1));

    rerender({ ids: ["b", "a"] });

    expect(result.current.map((d) => d.id)).toEqual(["a"]);
    await act(async () =>
      resolveSecond({
        data: {
          content: [
            { id: "a", name: "A" },
            { id: "b", name: "B" },
          ],
        },
      }),
    );
    await waitFor(() =>
      expect(result.current.map((d) => d.id)).toEqual(["b", "a"]),
    );
  });
});
