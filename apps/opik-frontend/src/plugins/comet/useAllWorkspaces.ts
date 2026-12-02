import { useQuery } from "@tanstack/react-query";
import uniqBy from "lodash/uniqBy";
import useUserWorkspacesLite from "@/plugins/comet/useUserWorkspacesLite";
import useUserInvitedWorkspaces from "@/plugins/comet/useUserInvitedWorkspaces";
import useOrganizationWideWorkspaces from "@/plugins/comet/useOrganizationWideWorkspaces";

type UseAllWorkspacesOptions = {
  enabled?: boolean;
};

export default function useAllWorkspaces(options?: UseAllWorkspacesOptions) {
  const enabled = Boolean(options?.enabled);
  const lite = useUserWorkspacesLite({ enabled });

  const fallbackEnabled = enabled && lite.isError;

  const { data: userInvitedWorkspaces } = useUserInvitedWorkspaces({
    enabled: fallbackEnabled,
  });
  const { data: organizationWideWorkspaces } = useOrganizationWideWorkspaces({
    enabled: fallbackEnabled,
  });

  const hasLite = lite.data !== undefined;
  const hasFallback =
    lite.isError && !!userInvitedWorkspaces && !!organizationWideWorkspaces;

  return useQuery({
    queryKey: ["all-user-workspaces", { enabled: true }],
    queryFn: async () => {
      if (hasLite) return lite.data;
      if (hasFallback) {
        return uniqBy(
          [...organizationWideWorkspaces, ...userInvitedWorkspaces],
          "workspaceId",
        );
      }
      return undefined;
    },
    enabled: hasLite || hasFallback,
  });
}
