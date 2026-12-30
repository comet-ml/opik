import { useMutation, useQueryClient } from "@tanstack/react-query";
import api from "@/api/api";

type MemberDeleteParams = { id: string };

const useMemberDelete = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: ({ id }: MemberDeleteParams) =>
      api.delete(`/v1/private/members/${id}`),
    onSettled: () => queryClient.invalidateQueries({ queryKey: ["members"] }),
  });
};

export default useMemberDelete;
