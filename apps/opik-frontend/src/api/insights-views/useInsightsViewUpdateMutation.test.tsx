import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api, { INSIGHTS_VIEWS_KEY } from "@/api/api";
import useInsightsViewUpdateMutation from "./useInsightsViewUpdateMutation";

const PINNED_KEY = [INSIGHTS_VIEWS_KEY, "pinned", { projectId: "p1" }];
const LIST_KEY = [INSIGHTS_VIEWS_KEY, { page: 1 }];

const renderMutation = () => {
  const client = new QueryClient();
  client.setQueryData(PINNED_KEY, { pinned: [], defaults: [] });
  client.setQueryData(LIST_KEY, { content: [] });
  const { result } = renderHook(() => useInsightsViewUpdateMutation(), {
    wrapper: ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={client}>{children}</QueryClientProvider>
    ),
  });
  return { client, result };
};

describe("useInsightsViewUpdateMutation", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(api, "patch").mockResolvedValue({ data: { id: "d1" } });
  });

  it("keeps the sidebar's pinned dashboards when only the config is saved", async () => {
    const { client, result } = renderMutation();

    await act(() =>
      result.current.mutateAsync({
        dashboard: {
          id: "d1",
          config: { version: 1, sections: [], lastModified: 0 },
        },
      }),
    );

    expect(client.getQueryState(PINNED_KEY)?.isInvalidated).toBe(false);
    expect(client.getQueryState(LIST_KEY)?.isInvalidated).toBe(true);
  });

  it("refreshes the sidebar's pinned dashboards after a rename", async () => {
    const { client, result } = renderMutation();

    await act(() =>
      result.current.mutateAsync({ dashboard: { id: "d1", name: "Costs" } }),
    );

    expect(client.getQueryState(PINNED_KEY)?.isInvalidated).toBe(true);
  });
});
