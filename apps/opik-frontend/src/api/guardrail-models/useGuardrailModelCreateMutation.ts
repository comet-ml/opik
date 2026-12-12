import { useMutation, useQueryClient } from "@tanstack/react-query";
import api, {
  GUARDRAIL_MODELS_KEY,
  GUARDRAIL_MODELS_REST_ENDPOINT,
} from "@/api/api";
import { extractIdFromLocation } from "@/lib/utils";

export type GuardrailModelCreatePayload = {
  name: string;
  description?: string;
  prompt: string;
  file: File;
};

type UseGuardrailModelCreateMutationParams = {
  model: GuardrailModelCreatePayload;
};

const useGuardrailModelCreateMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({ model }: UseGuardrailModelCreateMutationParams) => {
      const formData = new FormData();
      formData.append("name", model.name);
      if (model.description) {
        formData.append("description", model.description);
      }
      formData.append(
        "config",
        new Blob([JSON.stringify({ prompt: model.prompt })], {
          type: "application/json",
        }),
      );
      formData.append("file", model.file);

      const { headers } = await api.post(
        GUARDRAIL_MODELS_REST_ENDPOINT,
        formData,
      );

      return { id: extractIdFromLocation(headers?.location) };
    },
    onSettled: () => {
      return queryClient.invalidateQueries({
        queryKey: [GUARDRAIL_MODELS_KEY],
      });
    },
  });
};

export default useGuardrailModelCreateMutation;
