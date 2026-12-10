import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODEL_KEY,
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
  GUARDRAIL_TRAINING_RUNS_KEY,
} from "@/api/api";
import { extractIdFromLocation } from "@/lib/utils";

type UseGuardrailModelRetrainMutationParams = {
  modelId: string;
  file: File;
};

const useGuardrailModelRetrainMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({
      modelId,
      file,
    }: UseGuardrailModelRetrainMutationParams) => {
      const formData = new FormData();
      formData.append("file", file);

      const { headers } = await api.post(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}/runs`,
        formData,
      );

      return { id: extractIdFromLocation(headers?.location) };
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

export default useGuardrailModelRetrainMutation;
