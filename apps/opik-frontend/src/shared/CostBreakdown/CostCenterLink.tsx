import React from "react";
import { Link } from "@tanstack/react-router";
import upperFirst from "lodash/upperFirst";
import { Button } from "@/ui/button";
import usePluginsStore from "@/store/PluginsStore";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { CONFIGURATION_TABS } from "@/v2/constants/configuration";

type CostCenterLinkProps = {
  action: "add a price" | "add an Any provider row" | "manage prices";
};

const CostCenterLink: React.FC<CostCenterLinkProps> = ({ action }) => {
  const workspaceName = useActiveWorkspaceName();
  // Only the Comet plugin installs the Members tab, and inside Comet prices live on EM's admin page, not in Opik.
  const isInsideComet = usePluginsStore((state) =>
    Boolean(state.CollaboratorsTab),
  );
  const OpikCostCenterLink = usePluginsStore(
    (state) => state.OpikCostCenterLink,
  );

  if (isInsideComet) {
    const adminPath = `An organization admin can ${action} in Admin → Organization → `;
    return (
      <p className="comet-body-xs text-muted-slate">
        {OpikCostCenterLink ? (
          <>
            <span>{adminPath}</span>
            <OpikCostCenterLink label="Opik cost center" />
            <span>.</span>
          </>
        ) : (
          `${adminPath}Opik cost center.`
        )}
      </p>
    );
  }

  return (
    <Button variant="link" size="2xs" className="justify-start px-0" asChild>
      <Link
        to="/$workspaceName/configuration"
        params={{ workspaceName }}
        search={{ tab: CONFIGURATION_TABS.COST_CENTER }}
      >
        {`${upperFirst(action)} in the Cost center`}
      </Link>
    </Button>
  );
};

export default CostCenterLink;
