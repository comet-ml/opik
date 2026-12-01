import { useMutation, useQueryClient } from "@tanstack/react-query";
import { AxiosError } from "axios";
import api from "../api";
import { useToast } from "@/ui/use-toast";

export interface CancelInviteVariables {
  workspaceId: string;
  email: string;
}

export function useCancelInviteMutation() {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationKey: ["workspace", "cancel-invite"],
    mutationFn: async ({ workspaceId, email }: CancelInviteVariables) => {
      const { data } = await api.post("/workspaces/un-invite", {
        teamId: workspaceId,
        shareWithEmail: email,
      });

      return data;
    },
    onSuccess: (_, variables) => {
      toast({ description: "Invite cancelled" });
      queryClient.invalidateQueries({
        queryKey: [
          "workspace-email-invites",
          { workspaceId: variables.workspaceId },
        ],
      });
    },
    onError: (error) => {
      const axiosError = error as AxiosError<{ msg?: string }>;
      toast({
        description:
          axiosError?.response?.data?.msg || "Failed to cancel the invite",
        variant: "destructive",
      });
    },
  });
}
