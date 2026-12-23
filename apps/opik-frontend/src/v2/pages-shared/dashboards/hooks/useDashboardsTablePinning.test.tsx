import React from "react";
import { describe, it, expect, beforeEach, afterEach, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api, { DASHBOARDS_KEY } from "@/api/api";
import { Dashboard } from "@/types/dashboard";
import useAppStore from "@/store/AppStore";

import useDashboardsTablePinning from "./useDashboardsTablePinning";
import useDashboardPins from "./useDashboardPins";

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  trackEvent: vi.fn(),
}));

const makeDashboard = (id: string): Dashboard =>
  ({ id, name: `Dashboard ${id}` }) as Dashboard;

let queryClient: QueryClient;

const wrapper = ({ children }: { children: React.ReactNode }) => (
  <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
);

const seedPins = (ids: string[]) => {
  const { result } = renderHook(() => useDashboardPins());
  ids.forEach((id) => act(() => result.current.pin(id, "table")));
};

const renderPinning = (
  rows: Dashboard[],
  fetchByIds: (ids: string[]) => Promise<Dashboard[]>,
) => {
  vi.spyOn(api, "get").mockImplementation(async (_url, config) => {
    const params = config!.params as { dashboard_ids: string };
    return {
      data: { content: await fetchByIds(JSON.parse(params.dashboard_ids)) },
    };
  });
  return renderHook(
    () => {
      const pinning = useDashboardsTablePinning({ rows });
      const pins = useDashboardPins();
      return { ...pinning, pins };
    },
    { wrapper },
  );
};

describe("useDashboardsTablePinning", () => {
  beforeEach(() => {
    localStorage.clear();
    queryClient = new QueryClient();
    useAppStore.setState({ activeWorkspaceName: "ws" });
    vi.useFakeTimers({ shouldAdvanceTime: true });
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it("pins loaded rows to the top, most recent pin first", () => {
    seedPins(["a", "b"]);

    const { result } = renderPinning(
      [makeDashboard("a"), makeDashboard("b"), makeDashboard("c")],
      vi.fn(),
    );

    expect(result.current.pinningConfig.rowPinning.top).toEqual(["b", "a"]);
  });

  it("loads pinned dashboards that are not on the current page", async () => {
    seedPins(["far"]);

    const { result } = renderPinning([makeDashboard("a")], (ids) =>
      Promise.resolve(ids.map(makeDashboard)),
    );

    await waitFor(() =>
      expect(result.current.dashboards.map((d) => d.id)).toEqual(["far", "a"]),
    );
    expect(result.current.pinningConfig.rowPinning.top).toEqual(["far"]);
  });

  it("refetches pinned dashboards from other pages when the list is invalidated", async () => {
    seedPins(["far"]);
    let name = "Before";
    const fetchByIds = vi.fn((ids: string[]) =>
      Promise.resolve(ids.map((id) => ({ ...makeDashboard(id), name }))),
    );

    const { result } = renderPinning([makeDashboard("a")], fetchByIds);
    await waitFor(() =>
      expect(result.current.dashboards[0].name).toBe("Before"),
    );

    name = "After";
    await act(() =>
      queryClient.invalidateQueries({ queryKey: [DASHBOARDS_KEY] }),
    );

    await waitFor(() =>
      expect(result.current.dashboards[0].name).toBe("After"),
    );
  });

  it("drops pins of dashboards that no longer exist", async () => {
    seedPins(["gone"]);

    const { result } = renderPinning([makeDashboard("a")], () =>
      Promise.resolve([]),
    );

    await waitFor(() => expect(result.current.pins.ids).toEqual([]));
  });

  it("pins and unpins through the table's row pinning", () => {
    seedPins(["a"]);

    const { result } = renderPinning(
      [makeDashboard("a"), makeDashboard("b")],
      vi.fn(),
    );

    act(() =>
      result.current.pinningConfig.setRowPinning({ top: ["b"], bottom: [] }),
    );

    expect(result.current.pins.ids).toEqual(["b"]);
  });
});
