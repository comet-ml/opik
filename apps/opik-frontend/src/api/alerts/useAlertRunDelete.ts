import { useMutation, useQueryClient } from "@tanstack/react-query";
import api from "@/api/api";

type AlertRunDeleteParams = { id: string };

const useAlertRunDelete = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: ({ id }: AlertRunDeleteParams) =>
      api.delete(`/v1/private/alerts/runs/${id}`),
    onSettled: () =>
      queryClient.invalidateQueries({ queryKey: ["alert-runs"] }),
  });
};

export default useAlertRunDelete;
