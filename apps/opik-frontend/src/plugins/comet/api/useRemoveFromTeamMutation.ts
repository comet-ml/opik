import { useMutation, useQueryClient } from "@tanstack/react-query";
import api from "../api";
import { getServerMessage } from "@/plugins/comet/lib/serverMessage";
import { useToast } from "@/ui/use-toast";
import { WORKSPACE_USERS_ROLES_QUERY_KEY } from "./useWorkspaceUsersRoles";

export interface RemoveFromTeamVariables {
  teamId: string;
  userName: string;
}

const REMOVE_FROM_TEAM_ENDPOINT = "/workspaces/removeFromTeam";

async function removeFromTeamRequest(variables: RemoveFromTeamVariables) {
  const { data } = await api.post(REMOVE_FROM_TEAM_ENDPOINT, {
    teamId: variables.teamId,
    userName: variables.userName,
  });

  return data;
}

export function useRemoveFromTeamMutation() {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationKey: ["workspace", "remove-from-team"],
    mutationFn: removeFromTeamRequest,
    onSuccess: (_, variables) => {
      toast({ description: "User removed from team successfully" });
      queryClient.invalidateQueries({
        queryKey: ["workspace-members", { workspaceId: variables.teamId }],
      });
      queryClient.invalidateQueries({
        queryKey: [
          "workspace-email-invites",
          { workspaceId: variables.teamId },
        ],
      });
      queryClient.invalidateQueries({
        queryKey: ["workspace-permissions", { workspaceId: variables.teamId }],
      });
      queryClient.invalidateQueries({
        queryKey: [
          WORKSPACE_USERS_ROLES_QUERY_KEY,
          { workspaceId: variables.teamId },
        ],
      });
    },
    onError: (error) => {
      const message = getServerMessage(
        error,
        "Failed to remove user from team",
      );
      toast({ description: message, variant: "destructive" });
    },
  });
}
