import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  OPTIMIZATIONS_KEY,
  OPTIMIZATIONS_REST_ENDPOINT,
  PROJECTS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { Filters } from "@/types/filters";
import { processFilters } from "@/lib/filters";

export type UseOptimizationsCountParams = {
  workspaceName: string;
  projectId?: string;
  datasetId?: string;
  filters?: Filters;
};

export type UseOptimizationsCountResponse = {
  total: number;
};

const getOptimizationsCount = async (
  { signal }: QueryFunctionContext,
  { workspaceName, projectId, datasetId, filters }: UseOptimizationsCountParams,
) => {
  const endpoint = projectId
    ? `${PROJECTS_REST_ENDPOINT}${projectId}/optimizations/count`
    : `${OPTIMIZATIONS_REST_ENDPOINT}count`;

  const { data } = await api.get<UseOptimizationsCountResponse>(endpoint, {
    signal,
    params: {
      workspace_name: workspaceName,
      ...processFilters(filters),
      ...(datasetId && { dataset_id: datasetId }),
    },
  });

  return data;
};

export default function useOptimizationsCount(
  params: UseOptimizationsCountParams,
  options?: QueryConfig<UseOptimizationsCountResponse>,
) {
  return useQuery({
    queryKey: [OPTIMIZATIONS_KEY, params, "count"],
    queryFn: (context) => getOptimizationsCount(context, params),
    ...options,
  });
}
