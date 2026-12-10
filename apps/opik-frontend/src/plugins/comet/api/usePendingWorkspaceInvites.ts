import {
  QueryFunctionContext,
  useMutation,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import api, { QueryConfig } from "../api";
import { useToast } from "@/ui/use-toast";
import { getServerMessage } from "@/plugins/comet/lib/serverMessage";

export interface PendingWorkspaceInvite {
  workspaceCode: string;
  workspaceName: string;
  organizationName?: string;
  invitedBy: string;
}

const PENDING_INVITES_QUERY_KEY = "pending-workspace-invites";

const getPendingWorkspaceInvites = async ({ signal }: QueryFunctionContext) => {
  const { data } = await api.get<PendingWorkspaceInvite[]>(
    "/workspaces/pending-invites",
    { signal },
  );

  return data ?? [];
};

// invites to workspaces the current user has not accepted yet
export default function usePendingWorkspaceInvites(
  options?: QueryConfig<PendingWorkspaceInvite[]>,
) {
  return useQuery({
    queryKey: [PENDING_INVITES_QUERY_KEY, {}],
    queryFn: getPendingWorkspaceInvites,
    // a backend without the endpoint answers 404: show no invites rather than retry
    retry: false,
    ...options,
  });
}

export function useAcceptWorkspaceInviteMutation() {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationKey: ["workspace", "accept-invite"],
    mutationFn: async (invite: PendingWorkspaceInvite) => {
      const { data } = await api.get("/workspaces/claim", {
        params: { workspaceCode: invite.workspaceCode },
      });

      return data;
    },
    onSuccess: (_, invite) => {
      toast({
        description: `You joined the ${invite.workspaceName} workspace`,
      });
      queryClient.invalidateQueries({ queryKey: ["user-workspaces-lite"] });
      queryClient.invalidateQueries({ queryKey: ["user-invited-workspaces"] });
      queryClient.invalidateQueries({ queryKey: ["organizations"] });
    },
    onError: (error) => {
      toast({
        description: getServerMessage(error, "Failed to accept the invite"),
        variant: "destructive",
      });
    },
    // also after a failure: an invite that is gone (cancelled, already answered) must leave the list
    onSettled: () =>
      queryClient.invalidateQueries({ queryKey: [PENDING_INVITES_QUERY_KEY] }),
  });
}

export function useDeclineWorkspaceInviteMutation() {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationKey: ["workspace", "decline-invite"],
    mutationFn: async (invite: PendingWorkspaceInvite) => {
      const { data } = await api.post(
        "/workspaces/pending-invites/decline",
        null,
        { params: { workspaceCode: invite.workspaceCode } },
      );

      return data;
    },
    onSuccess: (_, invite) => {
      toast({
        description: `Invite to ${invite.workspaceName} declined`,
      });
    },
    onError: (error) => {
      toast({
        description: getServerMessage(error, "Failed to decline the invite"),
        variant: "destructive",
      });
    },
    // also after a failure: an invite that is gone (cancelled, already answered) must leave the list
    onSettled: () =>
      queryClient.invalidateQueries({ queryKey: [PENDING_INVITES_QUERY_KEY] }),
  });
}
