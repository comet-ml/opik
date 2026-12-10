import React from "react";
import { Navigate, useRouterState } from "@tanstack/react-router";
import omit from "lodash/omit";
import DashboardsTable from "@/v2/pages-shared/dashboards/DashboardsTable/DashboardsTable";
import { useActiveProjectId, useActiveWorkspaceName } from "@/store/AppStore";

const ProjectDashboardsPage: React.FunctionComponent = () => {
  const workspaceName = useActiveWorkspaceName();
  const projectId = useActiveProjectId()!;
  const legacyDashboardId = useRouterState({
    select: (s) =>
      (s.location.search as Record<string, unknown>).dashboardId as
        | string
        | undefined,
  });

  if (legacyDashboardId) {
    return (
      <Navigate
        to="/$workspaceName/projects/$projectId/dashboards/$dashboardId"
        params={{ workspaceName, projectId, dashboardId: legacyDashboardId }}
        search={(prev: Record<string, unknown>) => omit(prev, "dashboardId")}
        replace
      />
    );
  }

  return <DashboardsTable projectId={projectId} />;
};

export default ProjectDashboardsPage;
