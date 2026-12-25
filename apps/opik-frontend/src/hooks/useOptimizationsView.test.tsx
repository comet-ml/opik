import { beforeEach, describe, expect, it } from "vitest";
import { waitFor } from "@testing-library/react";
import { ACTIVE_OPTIMIZATION_FILTER } from "@/lib/optimizations";
import { processFilters } from "@/lib/filters";
import {
  COUNT_URL,
  OPTIMIZATIONS_URL,
  PROJECT_ID,
  WORKSPACE,
  apiGet,
  mockTotal,
  optimizationsCalls,
  renderWithQueryClient,
} from "@/testing/optimizationQueries";
import { useOptimizationsView } from "./useOptimizationsView";

describe("useOptimizationsView", () => {
  beforeEach(() => {
    apiGet.mockReset();
  });

  it("active-run probe reads the count, the list keeps its page size", async () => {
    mockTotal(3);

    const { result } = renderWithQueryClient(() =>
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
});
