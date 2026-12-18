import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api from "@/api/api";
import { ACTIVE_OPTIMIZATION_FILTER } from "@/lib/optimizations";
import { processFilters } from "@/lib/filters";
import { useOptimizationsExistence } from "./useOptimizationsExistence";
import { useOptimizationsView } from "./useOptimizationsView";
import useProjectOnboardingStats from "./useProjectOnboardingStats";

const WORKSPACE = "workspace";
const PROJECT_ID = "project-id";
const OPTIMIZATIONS_URL = `/v1/private/projects/${PROJECT_ID}/optimizations`;
const COUNT_URL = `${OPTIMIZATIONS_URL}/count`;

const get = vi.spyOn(api, "get");

const mockTotal = (total: number) =>
  get.mockResolvedValue({ data: { content: [], sortable_by: [], total } });

const optimizationsCalls = () =>
  get.mock.calls
    .filter(([url]) => String(url).startsWith(OPTIMIZATIONS_URL))
    .map(([url, config]) => [url, config?.params]);

const render = <T,>(hook: () => T) => {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(hook, { wrapper });
};

describe("optimization queries that read only the total", () => {
  beforeEach(() => get.mockReset());

  it.each([
    [0, true],
    [3, false],
  ])(
    "existence probe with total %i sets isEmpty to %s",
    async (total, isEmpty) => {
      mockTotal(total);

      const { result } = render(() =>
        useOptimizationsExistence({
          workspaceName: WORKSPACE,
          projectId: PROJECT_ID,
        }),
      );

      await waitFor(() => expect(result.current.isPending).toBe(false));
      expect(result.current.isEmpty).toBe(isEmpty);
      expect(optimizationsCalls()).toEqual([
        [COUNT_URL, { workspace_name: WORKSPACE }],
      ]);
    },
  );

  it("active-run probe reads the count, the list keeps its page size", async () => {
    mockTotal(3);

    const { result } = render(() =>
      useOptimizationsView({
        workspaceName: WORKSPACE,
        projectId: PROJECT_ID,
        page: 1,
        rowSelection: {},
        pollWhileInProgress: true,
      }),
    );

    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(optimizationsCalls()).toEqual([
      [
        COUNT_URL,
        {
          workspace_name: WORKSPACE,
          ...processFilters(ACTIVE_OPTIMIZATION_FILTER),
        },
      ],
      [OPTIMIZATIONS_URL, expect.objectContaining({ size: 100 })],
    ]);
  });

  it("onboarding stats read the optimizations count", async () => {
    mockTotal(3);

    const { result } = render(() => useProjectOnboardingStats(PROJECT_ID));

    await waitFor(() =>
      expect(result.current).toEqual({
        traceCount: 3,
        experimentCount: 3,
        optimizationCount: 3,
      }),
    );
    expect(optimizationsCalls()).toEqual([[COUNT_URL, expect.anything()]]);
  });
});
