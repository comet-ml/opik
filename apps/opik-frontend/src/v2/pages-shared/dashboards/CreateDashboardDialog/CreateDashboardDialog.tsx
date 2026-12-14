import React from "react";

import { RouteSidebarDialogProps } from "@/types/sidebar";
import DashboardDialog from "@/v2/pages-shared/dashboards/DashboardDialog/DashboardDialog";

const CreateDashboardDialog: React.FC<RouteSidebarDialogProps> = ({
  open,
  setOpen,
  projectId,
}) => (
  <DashboardDialog
    mode="create"
    projectId={projectId}
    open={open}
    setOpen={setOpen}
  />
);

export default CreateDashboardDialog;
