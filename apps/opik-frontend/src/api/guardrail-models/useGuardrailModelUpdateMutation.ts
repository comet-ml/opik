import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
} from "@/api/api";

export type GuardrailModelUpdatePayload = {
  /** A blank one removes the note. */
  description?: string;
  /** Replaces the prompt; applies from the next check, with no retrain. */
  prompt?: string;
};

type UseGuardrailModelUpdateMutationParams = {
  modelId: string;
  update: GuardrailModelUpdatePayload;
};

/** No default error handler: the caller presents errors against the field they are about. */
const useGuardrailModelUpdateMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({
      modelId,
      update,
    }: UseGuardrailModelUpdateMutationParams) => {
      const { data } = await api.patch(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}`,
        {
          ...(update.description !== undefined && {
            description: update.description,
          }),
          ...(update.prompt !== undefined && {
            config: { prompt: update.prompt },
          }),
        },
      );

      return data;
    },
    onSettled: (_, __, { modelId }) => {
      return Promise.all([
        queryClient.invalidateQueries({ queryKey: [GUARDRAIL_MODELS_KEY] }),
        queryClient.invalidateQueries({
          queryKey: [GUARDRAIL_MODEL_KEY, { modelId }],
        }),
      ]);
    },
  });
};

export default useGuardrailModelUpdateMutation;
