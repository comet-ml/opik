import React from "react";
import { describe, it, expect, beforeEach, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api from "@/api/api";
import useAppStore from "@/store/AppStore";
import useDashboardPins from "./useDashboardPins";
import useDeleteDashboards from "./useDeleteDashboards";

vi.mock("@/ui/use-toast", () => ({ useToast: () => ({ toast: vi.fn() }) }));

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  trackEvent: vi.fn(),
}));

const wrapper = ({ children }: { children: React.ReactNode }) => (
  <QueryClientProvider client={new QueryClient()}>
    {children}
  </QueryClientProvider>
);

const renderDelete = (projectId?: string) =>
  renderHook(
    () => ({
      deleteDashboards: useDeleteDashboards(projectId),
      pins: useDashboardPins(projectId),
    }),
    { wrapper },
  );

describe("useDeleteDashboards", () => {
  beforeEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
    useAppStore.setState({ activeWorkspaceName: "ws" });
  });

  it("deletes workspace dashboards and forgets their pins", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({ data: {} });
    const { result } = renderDelete();
    act(() => result.current.pins.pin("d1", "table"));

    act(() => result.current.deleteDashboards(["d1"]));

    await waitFor(() => expect(result.current.pins.isPinned("d1")).toBe(false));
    expect(post).toHaveBeenCalledWith("/v1/private/dashboards/delete-batch", {
      ids: ["d1"],
    });
  });

  it("deletes a project's dashboards and forgets that project's pins", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({ data: {} });
    const { result } = renderDelete("p1");
    act(() => result.current.pins.pin("d1", "table"));

    act(() => result.current.deleteDashboards(["d1"]));

    await waitFor(() => expect(result.current.pins.isPinned("d1")).toBe(false));
    expect(post).toHaveBeenCalledWith(
      "/v1/private/insights-views/delete-batch",
      { ids: ["d1"] },
    );
  });
});
