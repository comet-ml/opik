import React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { ExperimentPairRequest } from "@/api/datasets/useCompareExperimentsList";
import { DATASET_ITEM_SOURCE, ExperimentsCompare } from "@/types/datasets";
import useExperimentItemsData from "./useExperimentItemsData";

const { mockApiGet } = vi.hoisted(() => ({ mockApiGet: vi.fn() }));

vi.mock("@/api/api", () => ({
  default: { get: mockApiGet },
  COMPARE_EXPERIMENTS_KEY: "compare-experiments",
  DATASETS_REST_ENDPOINT: "/datasets/",
}));

vi.mock("@/api/datasets/useCompareExperimentsColumns", () => ({
  default: () => ({ data: { columns: [] }, isPending: false }),
}));

vi.mock("@/api/datasets/useExperimentsFeedbackScoresNames", () => ({
  default: () => ({ data: { scores: [] }, isPending: false }),
}));

vi.mock("@/api/datasets/useExperimentItemsStatistic", () => ({
  default: () => ({ data: { stats: [] } }),
}));

vi.mock("@/hooks/useDynamicColumnsCache", () => ({
  useDynamicColumnsCache: vi.fn(),
}));

const makeRow = (id: string): ExperimentsCompare => ({
  id,
  data: {},
  source: DATASET_ITEM_SOURCE.manual,
  created_at: "",
  last_updated_at: "",
  experiment_items: [],
});

const makeResponse = (id: string) => ({
  data: {
    content: [makeRow(id)],
    columns: [],
    total: 1,
    sortable_by: [],
  },
});

const oldPair: ExperimentPairRequest = {
  baselineId: "baseline-a",
  candidateId: "candidate-b",
  view: "all",
};

const newPair: ExperimentPairRequest = {
  baselineId: "baseline-a",
  candidateId: "candidate-c",
  view: "all",
};

describe("useExperimentItemsData pair rows", () => {
  beforeEach(() => {
    mockApiGet.mockReset();
  });

  it("does not show the previous pair's rows while an uncached page loads", async () => {
    let resolveNewPair:
      | ((response: ReturnType<typeof makeResponse>) => void)
      | undefined;
    mockApiGet.mockImplementation((_url, { params }) => {
      if (params.candidate_experiment_id === oldPair.candidateId) {
        return Promise.resolve(makeResponse("old-pair-row"));
      }

      return new Promise((resolve) => {
        resolveNewPair = resolve;
      });
    });

    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const wrapper = ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    );
    const hookParams = {
      workspaceName: "workspace",
      datasetId: "dataset",
      experimentsIds: ["baseline-a", "candidate-c"],
      filters: [],
      sorting: [],
      search: "",
      size: 10,
      truncate: true,
      setSelectedColumns: vi.fn(),
      dynamicColumnsKey: "test",
    };
    const { result, rerender } = renderHook(
      ({ pair, page }: { pair: ExperimentPairRequest; page: number }) =>
        useExperimentItemsData({ ...hookParams, pair, page }),
      {
        initialProps: { pair: oldPair, page: 1 },
        wrapper,
      },
    );

    await waitFor(() =>
      expect(result.current.rows).toEqual([makeRow("old-pair-row")]),
    );

    rerender({ pair: newPair, page: 2 });

    await waitFor(() => expect(result.current.isFetching).toBe(true));
    expect(result.current.rows).toEqual([]);
    expect(result.current.total).toBe(0);

    await act(async () => {
      resolveNewPair?.(makeResponse("new-pair-row"));
    });
    await waitFor(() =>
      expect(result.current.rows).toEqual([makeRow("new-pair-row")]),
    );
    queryClient.clear();
  });
});
