import React from "react";
import { Pin } from "lucide-react";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import useDashboardPins from "@/v2/pages-shared/dashboards/hooks/useDashboardPins";

type DashboardPinButtonProps = {
  dashboardId: string;
  projectId?: string;
};

const DashboardPinButton: React.FC<DashboardPinButtonProps> = ({
  dashboardId,
  projectId,
}) => {
  const { isPinned, pin, unpin } = useDashboardPins(projectId);
  const pinned = isPinned(dashboardId);
  const label = pinned ? "Unpin dashboard" : "Pin dashboard";

  return (
    <TooltipWrapper content={label}>
      <button
        type="button"
        aria-pressed={pinned}
        aria-label={label}
        className="comet-body-xs-accented flex h-6 shrink-0 items-center gap-1 rounded-md border border-border bg-primary-foreground py-1 pl-1 pr-1.5 text-foreground transition-colors hover:border-light-slate hover:bg-background"
        onClick={() =>
          pinned ? unpin(dashboardId, "page") : pin(dashboardId, "page")
        }
      >
        <Pin className="size-3 shrink-0 text-foreground-secondary" />
        <span>{pinned ? "Pinned" : "Unpinned"}</span>
      </button>
    </TooltipWrapper>
  );
};

export default DashboardPinButton;
