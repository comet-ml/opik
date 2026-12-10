import React from "react";
import BackButton from "@/shared/BackButton/BackButton";
import { MetricDateRangeSelect } from "@/v2/pages-shared/traces/MetricDateRangeSelect";
import DashboardAutoSaveIndicator from "@/v2/pages-shared/dashboards/DashboardAutoSaveIndicator/DashboardAutoSaveIndicator";
import DashboardPinButton from "@/v2/pages-shared/dashboards/DashboardPinButton/DashboardPinButton";
import ShareDashboardButton from "@/v2/pages-shared/dashboards/ShareDashboardButton/ShareDashboardButton";
import { DashboardSaveStatus } from "@/v2/pages-shared/dashboards/hooks/useDashboardPersistence";
import { Dashboard } from "@/types/dashboard";
import { Separator } from "@/ui/separator";
import { getDashboardsListPath } from "@/lib/dashboard/utils";

type DashboardHeaderProps = {
  dashboard?: Dashboard;
  projectId?: string;
  saveStatus: DashboardSaveStatus;
  dateRange: React.ComponentProps<typeof MetricDateRangeSelect>;
};

const DashboardHeader: React.FunctionComponent<DashboardHeaderProps> = ({
  dashboard,
  projectId,
  saveStatus,
  dateRange,
}) => (
  <>
    <div className="flex min-w-0 flex-1 flex-col gap-1">
      <div className="flex min-w-0 items-center">
        <BackButton
          to={getDashboardsListPath(Boolean(projectId))}
          tooltip="Back to dashboards"
          iconClassName="size-3.5"
          className="-ml-1"
        />
        <h1 className="comet-body-accented mr-1.5 truncate break-words leading-5">
          {dashboard?.name}
        </h1>
        {dashboard && (
          <DashboardPinButton
            dashboardId={dashboard.id}
            projectId={projectId}
          />
        )}
      </div>
      {dashboard?.description && (
        <p className="line-clamp-3 break-words text-base text-muted-slate">
          {dashboard.description}
        </p>
      )}
    </div>
    <div className="flex shrink-0 items-center gap-2">
      <DashboardAutoSaveIndicator saveStatus={saveStatus} />
      <MetricDateRangeSelect {...dateRange} hideAlltime />
      <Separator orientation="vertical" className="mx-2 h-4" />
      <ShareDashboardButton />
    </div>
  </>
);

export default DashboardHeader;
