import { useQuery } from "@tanstack/react-query";
import api, {
  COMPARE_EXPERIMENTS_KEY,
  DATASETS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { DatasetItemColumn, ExperimentsCompare } from "@/types/datasets";
import { Filters } from "@/types/filters";
import { Sorting } from "@/types/sorting";
import { processFilters } from "@/lib/filters";
import { processSorting } from "@/lib/sorting";

export type ExperimentPairRequest = {
  baselineId: string;
  candidateId: string;
  view: "all" | "new_failures";
};

type UseCompareExperimentsListParams = {
  workspaceName: string;
  datasetId: string;
  experimentsIds: string[];
  pair?: ExperimentPairRequest;
  search?: string;
  filters?: Filters;
  sorting?: Sorting;
  truncate?: boolean;
  page: number;
  size: number;
};

export type UseCompareExperimentsListResponse = {
  content: ExperimentsCompare[];
  columns: DatasetItemColumn[];
  total: number;
  sortable_by: string[];
  counts?: {
    new_failures: number;
    comparable: number;
    excluded: number;
  };
};

export const getCompareExperimentsList = async (
  { signal }: { signal?: AbortSignal },
  {
    workspaceName,
    datasetId,
    experimentsIds,
    pair,
    search,
    filters,
    sorting,
    truncate = false,
    size,
    page,
  }: UseCompareExperimentsListParams,
) => {
  const { data } = await api.get<UseCompareExperimentsListResponse>(
    `${DATASETS_REST_ENDPOINT}${datasetId}/items/experiments/${pair ? "pair" : "items"}`,
    {
      signal,
      params: {
        workspace_name: workspaceName,
        ...(pair
          ? {
              baseline_experiment_id: pair.baselineId,
              candidate_experiment_id: pair.candidateId,
              view: pair.view,
            }
          : { experiment_ids: JSON.stringify(experimentsIds) }),
        ...processFilters(filters),
        ...processSorting(sorting),
        ...(search && { search }),
        truncate,
        size,
        page,
      },
    },
  );

  return data;
};

export default function useCompareExperimentsList(
  params: UseCompareExperimentsListParams,
  options?: QueryConfig<UseCompareExperimentsListResponse>,
) {
  return useQuery({
    queryKey: [COMPARE_EXPERIMENTS_KEY, params],
    queryFn: (context) => getCompareExperimentsList(context, params),
    ...options,
  });
}
