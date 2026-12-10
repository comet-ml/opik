import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
} from "@/api/api";

type UseGuardrailModelDeleteMutationParams = {
  modelId: string;
};

const useGuardrailModelDeleteMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({ modelId }: UseGuardrailModelDeleteMutationParams) => {
      const { data } = await api.delete(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}`,
      );

      return data;
    },
    // Removed once the request ends, after the panel has closed: a panel still reading it would refetch it.
    onSuccess: (_, { modelId }) => {
      queryClient.removeQueries({
        queryKey: [GUARDRAIL_MODEL_KEY, { modelId }],
      });
    },
    onSettled: () => {
      return queryClient.invalidateQueries({
        queryKey: [GUARDRAIL_MODELS_KEY],
      });
    },
  });
};

export default useGuardrailModelDeleteMutation;
