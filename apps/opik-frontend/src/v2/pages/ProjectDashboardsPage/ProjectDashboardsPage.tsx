import React from "react";
import DashboardsTable from "@/v2/pages-shared/dashboards/DashboardsTable/DashboardsTable";
import { useActiveProjectId } from "@/store/AppStore";

const ProjectDashboardsPage: React.FunctionComponent = () => (
  <DashboardsTable projectId={useActiveProjectId()!} />
);

export default ProjectDashboardsPage;
