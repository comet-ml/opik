import { useMutation, useQueryClient } from "@tanstack/react-query";
import api from "@/api/api";

type ApiKeyCreateParams = { name: string; workspaceId: string };

const useApiKeyCreate = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (params: ApiKeyCreateParams) =>
      api.post("/v1/private/api-keys", params),
    onSettled: () => queryClient.invalidateQueries({ queryKey: ["api-keys"] }),
  });
};

export default useApiKeyCreate;
