import { useMutation, useQueryClient } from "@tanstack/react-query";
import api from "../api";
import { getServerMessage } from "@/plugins/comet/lib/serverMessage";
import { useToast } from "@/ui/use-toast";
import { UserPermission } from "../types";

export interface WorkspaceUserPermissions {
  userName: string;
  permissions: UserPermission[];
}

export interface UpdateWorkspaceUsersPermissionsVariables {
  workspaceId: string;
  usersPermissions: WorkspaceUserPermissions[];
}

const UPDATE_WORKSPACE_USERS_PERMISSIONS_ENDPOINT =
  "/permissions/workspace/users";

async function updateWorkspaceUsersPermissionsRequest(
  variables: UpdateWorkspaceUsersPermissionsVariables,
) {
  const { data } = await api.post(UPDATE_WORKSPACE_USERS_PERMISSIONS_ENDPOINT, {
    workspaceId: variables.workspaceId,
    usersPermissions: variables.usersPermissions,
  });

  return data;
}

export function useUpdateWorkspaceUsersPermissionsMutation() {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationKey: ["workspace", "update-users-permissions"],
    mutationFn: updateWorkspaceUsersPermissionsRequest,
    onSuccess: (_, variables) => {
      toast({ description: "Permissions updated successfully" });
      queryClient.invalidateQueries({
        queryKey: [
          "workspace-permissions",
          { workspaceId: variables.workspaceId },
        ],
      });
    },
    onError: (error) => {
      const message = getServerMessage(
        error,
        "Failed to update workspace user permissions",
      );
      toast({ description: message, variant: "destructive" });
    },
  });
}
