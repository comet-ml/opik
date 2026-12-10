import React, { useCallback, useEffect } from "react";
import { useNavigate, useParams } from "@tanstack/react-router";

import Loader from "@/shared/Loader/Loader";
import { useMetricDateRangeWithQueryAndStorage } from "@/v2/pages-shared/traces/MetricDateRangeSelect";
import {
  resolveProjectDateRangeConfig,
  ProjectDateRangeConfig,
} from "@/v2/pages-shared/traces/resolveProjectDateRangeConfig";
import useProjectById from "@/api/projects/useProjectById";
import DashboardHeader from "@/v2/pages-shared/dashboards/DashboardHeader/DashboardHeader";
import DashboardContent from "@/v2/pages-shared/dashboards/DashboardContent/DashboardContent";
import { useDashboardLifecycle } from "@/v2/pages-shared/dashboards/hooks/useDashboardLifecycle";
import { DASHBOARD_SCOPE } from "@/types/dashboard";
import {
  useDashboardStore,
  selectSetRuntimeConfig,
} from "@/store/DashboardStore";
import useBreadcrumbsStore from "@/store/BreadcrumbsStore";
import PageBodyScrollContainer from "@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer";
import PageBodyStickyContainer from "@/shared/PageBodyStickyContainer/PageBodyStickyContainer";
import { isTemplateId } from "@/lib/dashboard/utils";
import { useActiveProjectId, useActiveWorkspaceName } from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";

type ProjectDashboardContentProps = {
  projectId: string;
  dashboardId: string;
  dateRangeConfig: ProjectDateRangeConfig;
};

const ProjectDashboardContent: React.FunctionComponent<
  ProjectDashboardContentProps
> = ({ projectId, dashboardId, dateRangeConfig }) => {
  const navigate = useNavigate();
  const workspaceName = useActiveWorkspaceName();
  const setBreadcrumbParam = useBreadcrumbsStore((state) => state.setParam);

  const {
    permissions: { canEditDashboards },
  } = usePermissions();

  const openDashboards = useCallback(
    () =>
      navigate({
        to: "/$workspaceName/projects/$projectId/dashboards",
        params: { workspaceName, projectId },
        replace: true,
      }),
    [navigate, workspaceName, projectId],
  );

  const isOldTemplateLink = isTemplateId(dashboardId);

  useEffect(() => {
    if (isOldTemplateLink) openDashboards();
  }, [isOldTemplateLink, openDashboards]);

  const { dashboard, isPending, saveStatus } = useDashboardLifecycle({
    dashboardId: isOldTemplateLink ? null : dashboardId,
    enabled: !isOldTemplateLink,
    scope: DASHBOARD_SCOPE.INSIGHTS,
    readOnly: !canEditDashboards,
  });

  const belongsToAnotherProject = Boolean(
    dashboard?.project_id && dashboard.project_id !== projectId,
  );
  const projectDashboard = belongsToAnotherProject ? undefined : dashboard;

  useEffect(() => {
    if (belongsToAnotherProject) openDashboards();
  }, [belongsToAnotherProject, openDashboards]);

  useEffect(() => {
    if (projectDashboard?.name) {
      setBreadcrumbParam("dashboardId", dashboardId, projectDashboard.name);
    }
  }, [dashboardId, projectDashboard?.name, setBreadcrumbParam]);

  const setRuntimeConfig = useDashboardStore(selectSetRuntimeConfig);

  const { dateRange, handleDateRangeChange, minDate, maxDate, dateRangeValue } =
    useMetricDateRangeWithQueryAndStorage({
      key: "dashboard_time_range",
      localStorageKey: "opik-project-insights-daterange",
      ...dateRangeConfig,
    });

  useEffect(() => {
    setRuntimeConfig({
      projectIds: [projectId],
      dateRange: dateRangeValue,
      dashboardId: projectDashboard?.id,
      dashboardScope: DASHBOARD_SCOPE.INSIGHTS,
    });

    return () => {
      setRuntimeConfig({});
    };
  }, [projectId, dateRangeValue, projectDashboard?.id, setRuntimeConfig]);

  if (!isPending && !isOldTemplateLink && !dashboard) {
    return (
      <div className="flex h-full items-center justify-center">
        <p className="text-muted-foreground">Dashboard not found</p>
      </div>
    );
  }

  return (
    <PageBodyScrollContainer>
      <PageBodyStickyContainer
        className="flex flex-wrap items-center justify-between gap-x-8 gap-y-2 pb-3 pt-6"
        direction="bidirectional"
        limitWidth
      >
        <DashboardHeader
          dashboard={projectDashboard}
          projectId={projectId}
          saveStatus={saveStatus}
          dateRange={{
            value: dateRange,
            onChangeValue: handleDateRangeChange,
            minDate,
            maxDate,
          }}
        />
      </PageBodyStickyContainer>

      <div className="px-6 pb-4 pt-1">
        {isPending && <Loader />}
        {!isPending && projectDashboard && <DashboardContent />}
      </div>
    </PageBodyScrollContainer>
  );
};

/**
 * Resolves the project before mounting the content.
 *
 * The date-range state below is backed by use-local-storage-state, which captures its
 * `defaultValue` once (useState) and writes that captured value into storage. A content mount that
 * happened while the project name was still unknown would therefore freeze the workspace 30-day
 * default and keep it after the demo project's 24h default arrived. Gating the mount makes the
 * captured value right by construction. A failed lookup reports not-pending, so this cannot hang.
 */
const ProjectDashboardPage: React.FunctionComponent = () => {
  const projectId = useActiveProjectId()!;
  const { dashboardId } = useParams({ strict: false }) as {
    dashboardId: string;
  };
  const { data: project, isPending: isProjectPending } = useProjectById(
    { projectId },
    { refetchOnMount: false },
  );

  if (isProjectPending) {
    return <Loader />;
  }

  return (
    <ProjectDashboardContent
      key={dashboardId}
      projectId={projectId}
      dashboardId={dashboardId}
      dateRangeConfig={resolveProjectDateRangeConfig(project?.name)}
    />
  );
};

export default ProjectDashboardPage;
