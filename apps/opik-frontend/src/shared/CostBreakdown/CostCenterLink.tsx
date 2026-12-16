import React from "react";
import { Link } from "@tanstack/react-router";
import upperFirst from "lodash/upperFirst";
import { Button } from "@/ui/button";
import usePluginsStore from "@/store/PluginsStore";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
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
  const label = `${upperFirst(action)} in the Cost center`;
  const trackClick = (target: "opik" | "em") =>
    trackEvent(OpikEvent.COST_CENTER_LINK_CLICKED, {
      source: action === "manage prices" ? "cost_card" : "no_price",
      target,
    });

  if (isInsideComet) {
    const adminText = (
      <p className="comet-body-xs text-muted-slate">
        {`An organization admin can ${action} in Admin → Organization → Opik cost center.`}
      </p>
    );
    return OpikCostCenterLink ? (
      <OpikCostCenterLink
        label={label}
        fallback={adminText}
        onClick={() => trackClick("em")}
      />
    ) : (
      adminText
    );
  }

  return (
    <Button variant="link" size="2xs" className="justify-start px-0" asChild>
      <Link
        to="/$workspaceName/configuration"
        params={{ workspaceName }}
        search={{ tab: CONFIGURATION_TABS.COST_CENTER }}
        onClick={() => trackClick("opik")}
      >
        {label}
      </Link>
    </Button>
  );
};

export default CostCenterLink;
