import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { GuardrailModel } from "@/types/guardrails";

type UseGuardrailModelByIdParams = {
  modelId: string;
};

export const getGuardrailModelById = async (
  { signal }: QueryFunctionContext,
  { modelId }: UseGuardrailModelByIdParams,
) => {
  const { data } = await api.get<GuardrailModel>(
    `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}`,
    { signal },
  );

  return data;
};

export default function useGuardrailModelById(
  params: UseGuardrailModelByIdParams,
  options?: QueryConfig<GuardrailModel>,
) {
  return useQuery({
    queryKey: [GUARDRAIL_MODEL_KEY, params],
    queryFn: (context) => getGuardrailModelById(context, params),
    ...options,
  });
}
