import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
  GUARDRAIL_TRAINING_RUNS_KEY,
} from "@/api/api";

type UseGuardrailTrainingRunCancelMutationParams = {
  modelId: string;
  runId: string;
};

/** Ends a run that has not ended yet; a 409 once it has is shown by the caller. */
const useGuardrailTrainingRunCancelMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({
      modelId,
      runId,
    }: UseGuardrailTrainingRunCancelMutationParams) => {
      const { data } = await api.post(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}/runs/${runId}/cancel`,
      );

      return data;
    },
    onSettled: (_, __, { modelId }) => {
      return Promise.all([
        queryClient.invalidateQueries({ queryKey: [GUARDRAIL_MODELS_KEY] }),
        queryClient.invalidateQueries({
          queryKey: [GUARDRAIL_MODEL_KEY, { modelId }],
        }),
        queryClient.invalidateQueries({
          queryKey: [GUARDRAIL_TRAINING_RUNS_KEY, { modelId }],
        }),
      ]);
    },
  });
};

export default useGuardrailTrainingRunCancelMutation;
