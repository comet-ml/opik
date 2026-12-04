import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
} from "@/types/guardrails";
import { Sorting } from "@/types/sorting";
import { processSorting } from "@/lib/sorting";

type UseGuardrailModelsListParams = {
  // Not sent: the workspace travels in the request headers. It is part of the params so that
  // switching workspace produces a different query key.
  workspaceName: string;
  sorting?: Sorting;
  search?: string;
  /** Only the models with a serving run, the ones a rule can use. */
  usableOnly?: boolean;
  latestRunStatus?: GUARDRAIL_TRAINING_RUN_STATUS;
  page: number;
  size: number;
};

export type UseGuardrailModelsListResponse = {
  content: GuardrailModel[];
  sortable_by: string[];
  total: number;
};

const getGuardrailModelsList = async (
  { signal }: QueryFunctionContext,
  {
    sorting,
    search,
    usableOnly,
    latestRunStatus,
    size,
    page,
  }: UseGuardrailModelsListParams,
) => {
  const { data } = await api.get<UseGuardrailModelsListResponse>(
    GUARDRAIL_MODELS_REST_ENDPOINT,
    {
      signal,
      params: {
        ...processSorting(sorting),
        ...(search && { name: search }),
        ...(usableOnly && { usable_only: true }),
        ...(latestRunStatus && { latest_run_status: latestRunStatus }),
        size,
        page,
      },
    },
  );

  return data;
};

export default function useGuardrailModelsList(
  params: UseGuardrailModelsListParams,
  options?: QueryConfig<UseGuardrailModelsListResponse>,
) {
  return useQuery({
    queryKey: [GUARDRAIL_MODELS_KEY, params],
    queryFn: (context) => getGuardrailModelsList(context, params),
    ...options,
  });
}
