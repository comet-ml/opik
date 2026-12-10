import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import {
  QueryClient,
  QueryClientProvider,
  useQuery,
} from "@tanstack/react-query";
import api, { INSIGHTS_VIEWS_KEY } from "@/api/api";
import useAppStore, { useActiveProjectId } from "@/store/AppStore";
import usePinnedEntities, {
  getPinnedEntitiesKey,
} from "@/hooks/usePinnedEntities";
import { DASHBOARDS_PIN_ENTITY_TYPE } from "@/lib/dashboard/utils";
import useProjectPinnedDashboards from "./useProjectPinnedDashboards";
import useDashboardsTablePinning from "./useDashboardsTablePinning";

const urlParams = vi.hoisted(() => ({
  projectId: undefined as string | undefined,
}));

vi.mock("@tanstack/react-router", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useParams: ({ select }: { select: (params: object) => unknown }) =>
    select(urlParams),
}));

const pinsKey = getPinnedEntitiesKey(DASHBOARDS_PIN_ENTITY_TYPE, "ws", "p1");

const view = (id: string, name: string) => ({ id, name });

const mockPinned = (pinned: object[], defaults: object[]) =>
  vi.spyOn(api, "get").mockResolvedValue({ data: { pinned, defaults } });

const renderSidebarItems = () =>
  renderHook(
    () => {
      const projectId = useActiveProjectId() ?? undefined;
      const { ids } = usePinnedEntities(DASHBOARDS_PIN_ENTITY_TYPE, projectId);
      return { ids, items: useProjectPinnedDashboards(ids) };
    },
    {
      wrapper: ({ children }: { children: React.ReactNode }) => (
        <QueryClientProvider client={new QueryClient()}>
          {children}
        </QueryClientProvider>
      ),
    },
  );

describe("useProjectPinnedDashboards", () => {
  beforeEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
    urlParams.projectId = undefined;
    useAppStore.setState({
      activeWorkspaceName: "ws",
      activeProjectId: "p1",
    });
  });

  it("pins the project defaults in a browser with no pins yet", async () => {
    mockPinned([], [view("d1", "Project overview")]);

    const { result } = renderSidebarItems();

    await waitFor(() =>
      expect(result.current.items).toEqual([
        { id: "d1", name: "Project overview" },
      ]),
    );
    expect(result.current.ids).toEqual(["d1"]);
  });

  it("does not pin defaults again once this browser has pins", async () => {
    localStorage.setItem(pinsKey, JSON.stringify([]));
    const get = mockPinned([], [view("d1", "Project overview")]);

    const { result } = renderSidebarItems();

    await waitFor(() => expect(get).toHaveBeenCalled());
    expect(result.current.ids).toEqual([]);
    expect(result.current.items).toEqual([]);
  });

  it("shows pinned dashboards in pin order", async () => {
    localStorage.setItem(pinsKey, JSON.stringify(["b", "a"]));
    mockPinned([view("a", "A"), view("b", "B")], []);

    const { result } = renderSidebarItems();

    await waitFor(() =>
      expect(result.current.items).toEqual([
        { id: "b", name: "B" },
        { id: "a", name: "A" },
      ]),
    );
  });

  it("does not pin the previous project's defaults after switching projects", async () => {
    let resolveSecond: (value: unknown) => void = () => {};
    let secondDeferred = false;
    vi.spyOn(api, "get").mockImplementation((_url, config) => {
      const projectId = (config?.params as { project_id?: string } | undefined)
        ?.project_id;
      if (projectId === "p2" && !secondDeferred) {
        secondDeferred = true;
        return new Promise((resolve) => {
          resolveSecond = resolve;
        });
      }
      const id = projectId === "p1" ? "d1" : "d2";
      return Promise.resolve({
        data: { pinned: [], defaults: [view(id, "Project overview")] },
      });
    });

    const { result } = renderSidebarItems();
    await waitFor(() => expect(result.current.ids).toEqual(["d1"]));

    act(() => useAppStore.setState({ activeProjectId: "p2" }));
    await waitFor(() =>
      expect(api.get).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({
          params: expect.objectContaining({ project_id: "p2" }),
        }),
      ),
    );

    const p2Key = getPinnedEntitiesKey(DASHBOARDS_PIN_ENTITY_TYPE, "ws", "p2");
    expect(localStorage.getItem(p2Key)).toBeNull();

    await act(async () =>
      resolveSecond({
        data: { pinned: [], defaults: [view("d2", "Project overview")] },
      }),
    );
    await waitFor(() => expect(result.current.ids).toEqual(["d2"]));
  });

  it("waits for the active project to match the project in the URL", async () => {
    urlParams.projectId = "p2";
    const get = mockPinned([], [view("d1", "Project overview")]);

    renderSidebarItems();
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(get).not.toHaveBeenCalled();

    act(() => useAppStore.setState({ activeProjectId: "p2" }));

    await waitFor(() =>
      expect(get).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({
          params: expect.objectContaining({ project_id: "p2" }),
        }),
      ),
    );
    expect(get).not.toHaveBeenCalledWith(
      expect.anything(),
      expect.objectContaining({
        params: expect.objectContaining({ project_id: "p1" }),
      }),
    );
  });

  it("keeps the sidebar's pins and the table's pinned rows in separate cache entries", async () => {
    localStorage.setItem(pinsKey, JSON.stringify(["x"]));
    mockPinned([view("x", "X")], []);
    const fetchByIds = vi.fn().mockResolvedValue([view("x", "X")]);

    const { result } = renderHook(
      () => {
        const projectId = useActiveProjectId() ?? undefined;
        const { ids } = usePinnedEntities(
          DASHBOARDS_PIN_ENTITY_TYPE,
          projectId,
        );
        return {
          sidebarItems: useProjectPinnedDashboards(ids),
          table: useDashboardsTablePinning({
            projectId: "p1",
            rows: [],
            queryKey: INSIGHTS_VIEWS_KEY,
            fetchByIds,
          }),
        };
      },
      {
        wrapper: ({ children }: { children: React.ReactNode }) => (
          <QueryClientProvider client={new QueryClient()}>
            {children}
          </QueryClientProvider>
        ),
      },
    );

    await waitFor(() => {
      expect(result.current.sidebarItems).toEqual([{ id: "x", name: "X" }]);
      expect(result.current.table.dashboards).toEqual([view("x", "X")]);
    });
  });

  it("refreshes the project's dashboards list once its defaults are pinned", async () => {
    mockPinned([], [view("d1", "Project overview")]);
    const listFn = vi.fn().mockResolvedValue([]);

    const { result } = renderHook(
      () => {
        useQuery({
          queryKey: [INSIGHTS_VIEWS_KEY, { page: 1 }],
          queryFn: listFn,
        });
        const { ids } = usePinnedEntities(DASHBOARDS_PIN_ENTITY_TYPE, "p1");
        return useProjectPinnedDashboards(ids);
      },
      {
        wrapper: ({ children }: { children: React.ReactNode }) => (
          <QueryClientProvider client={new QueryClient()}>
            {children}
          </QueryClientProvider>
        ),
      },
    );

    await waitFor(() =>
      expect(result.current).toEqual([{ id: "d1", name: "Project overview" }]),
    );
    await waitFor(() => expect(listFn).toHaveBeenCalledTimes(2));
  });
});
