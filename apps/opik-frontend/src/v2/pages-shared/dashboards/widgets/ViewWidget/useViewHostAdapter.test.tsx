import React from "react";
import { describe, it, expect, vi, beforeEach } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { AxiosError, AxiosResponse } from "axios";

const post = vi.fn();
const themeMode = vi.hoisted(() => ({ current: "light" }));

vi.mock("@/api/api", () => ({
  default: { post: (...args: unknown[]) => post(...args) },
  DASHBOARDS_REST_ENDPOINT: "/v1/private/dashboards/",
  INSIGHTS_VIEWS_REST_ENDPOINT: "/v1/private/insights-views/",
}));
vi.mock("@/contexts/theme-provider", () => ({
  useTheme: () => ({ themeMode: themeMode.current }),
}));

import useViewHostAdapter from "./useViewHostAdapter";
import { DASHBOARD_SCOPE } from "@/types/dashboard";

const httpError = (status: number, message = "failed") =>
  new AxiosError(message, String(status), undefined, undefined, {
    status,
    data: { errors: [message] },
  } as AxiosResponse);

const renderAdapterHook = (
  overrides: Partial<Parameters<typeof useViewHostAdapter>[0]> = {},
) => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
  return renderHook(
    () =>
      useViewHostAdapter({
        dashboardId: "d1",
        scope: DASHBOARD_SCOPE.WORKSPACE,
        widgetId: "w1",
        viewId: "v1",
        version: 2,
        intervalStart: "2026-11-01T00:00:00Z",
        intervalEnd: "2026-11-02T00:00:00Z",
        retryNotFound: false,
        refreshKey: 0,
        ...overrides,
      }),
    { wrapper },
  );
};

const renderAdapter = (
  overrides: Partial<Parameters<typeof useViewHostAdapter>[0]> = {},
) => renderAdapterHook(overrides).result.current.adapter;

describe("useViewHostAdapter", () => {
  beforeEach(() => {
    post.mockReset();
    themeMode.current = "light";
  });

  it("ignores a request for a date range the widget has moved away from", async () => {
    let failOld: (error: unknown) => void = () => {};
    post.mockImplementationOnce(
      () => new Promise((_, reject) => (failOld = reject)),
    );
    post.mockResolvedValueOnce({ data: { results: [{ n: 2 }] } });
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const wrapper = ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    );
    const { result, rerender } = renderHook(
      ({ intervalStart }: { intervalStart: string }) =>
        useViewHostAdapter({
          dashboardId: "d1",
          scope: DASHBOARD_SCOPE.WORKSPACE,
          widgetId: "w1",
          viewId: "v1",
          version: 2,
          intervalStart,
          intervalEnd: "2026-11-30T00:00:00Z",
          retryNotFound: false,
          refreshKey: 0,
        }),
      { wrapper, initialProps: { intervalStart: "2026-11-01T00:00:00Z" } },
    );
    const input = { kind: "query", query_id: "q1" } as never;

    const oldRequest = result.current.adapter.fetchInput("rows", input);
    rerender({ intervalStart: "2026-11-23T00:00:00Z" });
    await result.current.adapter.fetchInput("rows", input);
    failOld(httpError(500));
    await expect(oldRequest).rejects.toThrow();
    await waitFor(() => expect(result.current.isFetching).toBe(false));

    expect(result.current.inputError).toBeNull();
    expect(result.current.getLoadedData()).toEqual({ rows: [{ n: 2 }] });
  });

  it("keeps the rows it loaded, by input name", async () => {
    post.mockResolvedValue({ data: { results: [{ n: 1 }] } });
    const { result } = renderAdapterHook();

    expect(result.current.getLoadedData()).toEqual({});
    await result.current.adapter.fetchInput("rows", {
      kind: "query",
      query_id: "q1",
    } as never);

    expect(result.current.getLoadedData()).toEqual({ rows: [{ n: 1 }] });
  });

  it("forgets an input's rows when loading it again fails", async () => {
    post.mockResolvedValueOnce({ data: { results: [{ n: 1 }] } });
    post.mockRejectedValueOnce(httpError(403));
    const { result } = renderAdapterHook();
    const input = { kind: "query", query_id: "q1" } as never;

    await result.current.adapter.fetchInput("rows", input);
    await expect(
      result.current.adapter.fetchInput("rows", input),
    ).rejects.toThrow();

    expect(result.current.getLoadedData()).toEqual({});
  });

  it("runs the widget query for the input and the pinned version with the dashboard window", async () => {
    post.mockResolvedValue({ data: { results: [{ n: 1 }] } });

    const rows = await renderAdapter().fetchInput("rows", {
      kind: "query",
      query_id: "q1",
    } as never);

    expect(rows).toEqual([{ n: 1 }]);
    expect(post).toHaveBeenCalledWith(
      "/v1/private/dashboards/d1/widgets/w1/query",
      {
        interval_start: "2026-11-01T00:00:00Z",
        interval_end: "2026-11-02T00:00:00Z",
        input: "rows",
        version: 2,
      },
      expect.anything(),
    );
  });

  it("uses the insights endpoint on an insights dashboard", async () => {
    post.mockResolvedValue({ data: { results: [] } });

    await renderAdapter({ scope: DASHBOARD_SCOPE.INSIGHTS }).fetchInput(
      "rows",
      {} as never,
    );

    expect(post.mock.calls[0][0]).toBe(
      "/v1/private/insights-views/d1/widgets/w1/query",
    );
  });

  it.each([
    [
      403,
      "Data is masked",
      "Views from custom queries can't be shown while your data is masked",
    ],
    [
      501,
      "Charts unavailable",
      "Custom charts are turned off for this workspace",
    ],
    [500, "Query failed", "boom"],
  ])(
    "explains a %s from the query endpoint",
    async (status, title, message) => {
      post.mockRejectedValue(httpError(status, "boom"));

      await expect(
        renderAdapter().fetchInput("rows", {} as never),
      ).rejects.toMatchObject({ message, status, title });
    },
  );

  it("does not query for a widget that is not saved yet", async () => {
    await expect(
      renderAdapter({ widgetId: undefined }).fetchInput("rows", {} as never),
    ).rejects.toThrow("Save the dashboard to load this view's data");
    expect(post).not.toHaveBeenCalled();
  });

  it("follows the Opik theme", () => {
    themeMode.current = "dark";
    expect(renderAdapter().theme).toBe("dark");
  });
});
