import { keepPreviousData, useQuery } from "@tanstack/react-query";
import uniqBy from "lodash/uniqBy";
import useUserWorkspacesLite from "@/plugins/comet/useUserWorkspacesLite";
import useUserInvitedWorkspaces from "@/plugins/comet/useUserInvitedWorkspaces";
import useAdminOrganizationWorkspaces from "@/plugins/comet/useAdminOrganizationWorkspaces";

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
  const { data: adminOrgWorkspaces } = useAdminOrganizationWorkspaces({
    enabled: fallbackEnabled,
  });

  const hasLite = lite.data !== undefined;
  const hasFallback =
    lite.isError && !!userInvitedWorkspaces && !!adminOrgWorkspaces;

  return useQuery({
    // the result is computed from the lite list, so the key follows it: invalidating this query alone
    // would recompute from the list it already has
    queryKey: [
      "all-user-workspaces",
      { enabled: true, liteUpdatedAt: lite.dataUpdatedAt },
    ],
    queryFn: async () => {
      if (hasLite) return lite.data;
      if (hasFallback) {
        return uniqBy(
          [...adminOrgWorkspaces, ...userInvitedWorkspaces],
          "workspaceId",
        );
      }
      return undefined;
    },
    enabled: hasLite || hasFallback,
    placeholderData: keepPreviousData,
  });
}
