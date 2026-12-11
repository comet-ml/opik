import React, { useEffect } from "react";
import { useParams } from "@tanstack/react-router";

import {
  useDashboardStore,
  selectSetRuntimeConfig,
} from "@/store/DashboardStore";
import useBreadcrumbsStore from "@/store/BreadcrumbsStore";
import { useMetricDateRangeWithQueryAndStorage } from "@/v2/pages-shared/traces/MetricDateRangeSelect";
import { DASHBOARD_SCOPE } from "@/types/dashboard";
import Loader from "@/shared/Loader/Loader";
import { useDashboardLifecycle } from "@/v2/pages-shared/dashboards/hooks/useDashboardLifecycle";
import DashboardHeader from "@/v2/pages-shared/dashboards/DashboardHeader/DashboardHeader";
import DashboardContent from "@/v2/pages-shared/dashboards/DashboardContent/DashboardContent";
import { usePermissions } from "@/contexts/PermissionsContext";

const DashboardPage: React.FunctionComponent = () => {
  const { dashboardId } = useParams({ strict: false }) as {
    dashboardId: string;
  };
  const setBreadcrumbParam = useBreadcrumbsStore((state) => state.setParam);

  const {
    permissions: { canEditDashboards },
  } = usePermissions();

  const { dashboard, isPending, saveStatus } = useDashboardLifecycle({
    dashboardId,
    enabled: Boolean(dashboardId),
    readOnly: !canEditDashboards,
  });

  const setRuntimeConfig = useDashboardStore(selectSetRuntimeConfig);

  const { dateRange, handleDateRangeChange, minDate, maxDate, dateRangeValue } =
    useMetricDateRangeWithQueryAndStorage({
      key: "dashboard_time_range",
      localStorageKey: "opik-workspace-dashboard-daterange",
    });

  useEffect(() => {
    setRuntimeConfig({
      dateRange: dateRangeValue,
      dashboardId: dashboard?.id,
      dashboardScope: DASHBOARD_SCOPE.WORKSPACE,
    });
  }, [dateRangeValue, dashboard?.id, setRuntimeConfig]);

  useEffect(() => {
    if (dashboard?.name) {
      setBreadcrumbParam("dashboardId", dashboardId, dashboard.name);
    }
  }, [dashboardId, dashboard?.name, setBreadcrumbParam]);

  if (isPending) {
    return <Loader />;
  }

  if (!dashboard) {
    return (
      <div className="flex h-full items-center justify-center">
        <p className="text-muted-foreground">Dashboard not found</p>
      </div>
    );
  }

  return (
    <>
      <div className="sticky top-0 z-10 -mx-6 flex items-center justify-between gap-4 bg-soft-background px-6 pb-3 pt-4">
        <DashboardHeader
          dashboard={dashboard}
          saveStatus={saveStatus}
          dateRange={{
            value: dateRange,
            onChangeValue: handleDateRangeChange,
            minDate,
            maxDate,
          }}
        />
      </div>
      <div className="pb-4 pt-1">
        <DashboardContent />
      </div>
    </>
  );
};

export default DashboardPage;
