import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
} from "@/api/api";

type UseGuardrailModelDeleteMutationParams = {
  modelId: string;
};

/**
 * No default error handler: a 409, the model is used by a policy rule, is shown by the caller where
 * the delete was asked for.
 */
const useGuardrailModelDeleteMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({ modelId }: UseGuardrailModelDeleteMutationParams) => {
      const { data } = await api.delete(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}`,
      );

      // A deleted model reopened in the same session must not come back from the cache.
      queryClient.removeQueries({
        queryKey: [GUARDRAIL_MODEL_KEY, { modelId }],
      });

      return data;
    },
    onSettled: () => {
      return queryClient.invalidateQueries({
        queryKey: [GUARDRAIL_MODELS_KEY],
      });
    },
  });
};

export default useGuardrailModelDeleteMutation;
