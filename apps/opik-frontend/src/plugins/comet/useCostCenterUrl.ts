import { useActiveWorkspaceName } from "@/store/AppStore";
import useAllWorkspaces from "@/plugins/comet/useAllWorkspaces";
import useOrganizations from "@/plugins/comet/useOrganizations";
import useUser from "@/plugins/comet/useUser";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import { buildUrl } from "@/plugins/comet/utils";

const useCostCenterUrl = (): string | null => {
  const activeWorkspaceName = useActiveWorkspaceName();
  const { data: user } = useUser({ staleTime: Infinity });
  const { data: allWorkspaces } = useAllWorkspaces({
    enabled: !!user?.loggedIn,
  });
  const { data: organizations } = useOrganizations({
    enabled: !!user?.loggedIn,
    staleTime: Infinity,
  });

  const workspace = allWorkspaces?.find(
    (w) => w.workspaceName === activeWorkspaceName,
  );
  const organization = organizations?.find(
    (org) => org.id === workspace?.organizationId,
  );

  // The page is admin-only: EM bounces anyone else back to Opik with no explanation.
  if (!organization || organization.role !== ORGANIZATION_ROLE_TYPE.admin) {
    return null;
  }

  return buildUrl(
    `organizations/${organization.id}/model-prices`,
    activeWorkspaceName,
  );
};

export default useCostCenterUrl;
