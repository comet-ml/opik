import React from "react";
import { Tag } from "@/ui/tag";
import ExplainerIcon from "@/shared/ExplainerIcon/ExplainerIcon";
import { EXPLAINER_ID, EXPLAINERS_MAP } from "@/v2/constants/explainers";

type CostCenterHeaderProps = {
  organizationName?: string;
  canEdit: boolean;
  isAccessPending: boolean;
  actions?: React.ReactNode;
};

const describeAccess = (
  organizationName: string | undefined,
  canEdit: boolean,
  isAccessPending: boolean,
) => {
  if (isAccessPending) {
    return organizationName
      ? `One list for every workspace in ${organizationName}.`
      : "Checking who can edit these prices.";
  }
  if (!organizationName) {
    return undefined;
  }
  const scope = `One list for every workspace in ${organizationName}.`;
  return canEdit
    ? `${scope} You can edit it because you are an organization admin.`
    : `${scope} Only organization admins can change it.`;
};

const CostCenterHeader: React.FC<CostCenterHeaderProps> = ({
  organizationName,
  canEdit,
  isAccessPending,
  actions,
}) => {
  const access = describeAccess(organizationName, canEdit, isAccessPending);
  const isViewOnly = !canEdit && !isAccessPending;
  return (
    <div className="mb-4 flex flex-col gap-1">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-1">
          <h2 className="comet-title-xs">Cost center</h2>
          <ExplainerIcon
            {...EXPLAINERS_MAP[EXPLAINER_ID.what_is_the_cost_center]}
          />
        </div>
        {actions}
      </div>
      {(isViewOnly || access) && (
        <div className="comet-body-s flex flex-wrap items-center gap-x-2 gap-y-1 text-muted-slate">
          {isViewOnly && (
            <Tag variant="yellow" size="md">
              View only · ask an organization admin
            </Tag>
          )}
          {access && <span>{access}</span>}
        </div>
      )}
    </div>
  );
};

export default CostCenterHeader;
