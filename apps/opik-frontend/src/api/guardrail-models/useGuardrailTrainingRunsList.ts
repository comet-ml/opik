import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODELS_REST_ENDPOINT,
  GUARDRAIL_TRAINING_RUNS_KEY,
  QueryConfig,
} from "@/api/api";
import { GuardrailTrainingRun } from "@/types/guardrails";

type UseGuardrailTrainingRunsListParams = {
  modelId: string;
  page: number;
  size: number;
};

export type UseGuardrailTrainingRunsListResponse = {
  content: GuardrailTrainingRun[];
  total: number;
};

/** A model's runs, newest first, as the API orders them. */
const getGuardrailTrainingRunsList = async (
  { signal }: QueryFunctionContext,
  { modelId, page, size }: UseGuardrailTrainingRunsListParams,
) => {
  const { data } = await api.get<UseGuardrailTrainingRunsListResponse>(
    `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}/runs`,
    { signal, params: { page, size } },
  );

  return data;
};

export default function useGuardrailTrainingRunsList(
  params: UseGuardrailTrainingRunsListParams,
  options?: QueryConfig<UseGuardrailTrainingRunsListResponse>,
) {
  return useQuery({
    queryKey: [GUARDRAIL_TRAINING_RUNS_KEY, params],
    queryFn: (context) => getGuardrailTrainingRunsList(context, params),
    ...options,
  });
}
