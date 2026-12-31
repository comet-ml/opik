import { useMemo } from "react";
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

  const invited = useUserInvitedWorkspaces({ enabled: fallbackEnabled });
  const organizationWide = useOrganizationWideWorkspaces({
    enabled: fallbackEnabled,
  });

  // computed from the lists above, so refreshing one of them is all it takes to refresh this one
  const data = useMemo(() => {
    if (lite.data !== undefined) return lite.data;
    if (lite.isError && invited.data && organizationWide.data) {
      return uniqBy([...organizationWide.data, ...invited.data], "workspaceId");
    }
    return undefined;
  }, [lite.data, lite.isError, invited.data, organizationWide.data]);

  const isLoading =
    lite.isLoading ||
    (fallbackEnabled && (invited.isLoading || organizationWide.isLoading));

  return { data, isLoading, isPending: data === undefined };
}
