import React from "react";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useAllWorkspaces from "@/plugins/comet/useAllWorkspaces";
import useOrganizations from "@/plugins/comet/useOrganizations";
import useUser from "@/plugins/comet/useUser";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import { buildUrl } from "@/plugins/comet/utils";
import { Button } from "@/ui/button";

export type OpikCostCenterLinkProps = {
  label: string;
  fallback: React.ReactNode;
  onClick?: () => void;
};

const OpikCostCenterLink: React.FC<OpikCostCenterLinkProps> = ({
  label,
  fallback,
  onClick,
}) => {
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
  if (organization?.role !== ORGANIZATION_ROLE_TYPE.admin) {
    return fallback;
  }

  return (
    <Button variant="link" size="2xs" className="justify-start px-0" asChild>
      <a
        href={buildUrl(
          `organizations/${organization.id}/model-prices`,
          activeWorkspaceName,
        )}
        target="_blank"
        rel="noopener noreferrer"
        onClick={onClick}
      >
        {label}
      </a>
    </Button>
  );
};

export default OpikCostCenterLink;
