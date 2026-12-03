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

  const invited = useUserInvitedWorkspaces({ enabled: fallbackEnabled });
  const adminOrg = useAdminOrganizationWorkspaces({
    enabled: fallbackEnabled,
  });
  const userInvitedWorkspaces = invited.data;
  const adminOrgWorkspaces = adminOrg.data;

  const hasLite = lite.data !== undefined;
  const hasFallback =
    lite.isError && !!userInvitedWorkspaces && !!adminOrgWorkspaces;

  return useQuery({
    // the result is computed from the lists above, so the key follows them: invalidating this query alone
    // would recompute from the lists it already has
    queryKey: [
      "all-user-workspaces",
      {
        enabled: true,
        sourcesUpdatedAt: [
          lite.dataUpdatedAt,
          invited.dataUpdatedAt,
          adminOrg.dataUpdatedAt,
        ],
      },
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
