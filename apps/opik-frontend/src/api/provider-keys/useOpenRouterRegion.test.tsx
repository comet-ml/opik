import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { renderHook, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import api from "@/api/api";
import useOpenRouterRegion from "./useOpenRouterRegion";

describe("useOpenRouterRegion", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("serves a reader that mounts later from the cache instead of refetching", async () => {
    const get = vi.spyOn(api, "get").mockResolvedValue({
      data: { region: "eu", unavailable_decision_models: [] },
    });
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const wrapper = ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    );

    const first = renderHook(
      () => useOpenRouterRegion({ workspaceName: "workspace" }),
      { wrapper },
    );
    await waitFor(() => expect(first.result.current.data?.region).toBe("eu"));

    const second = renderHook(
      () => useOpenRouterRegion({ workspaceName: "workspace" }),
      { wrapper },
    );

    expect(second.result.current.data?.region).toBe("eu");
    expect(second.result.current.isFetching).toBe(false);
    expect(get).toHaveBeenCalledTimes(1);
  });
});
