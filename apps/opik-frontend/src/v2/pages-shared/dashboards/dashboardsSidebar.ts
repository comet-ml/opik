import { RouteSidebar } from "@/types/sidebar";
import {
  DASHBOARDS_PIN_ENTITY_TYPE,
  getDashboardPath,
} from "@/lib/dashboard/utils";
import useDashboardsByIds from "@/api/dashboards/useDashboardsByIds";
import useProjectPinnedDashboards from "@/v2/pages-shared/dashboards/hooks/useProjectPinnedDashboards";
import CreateDashboardDialog from "@/v2/pages-shared/dashboards/CreateDashboardDialog/CreateDashboardDialog";

const createDashboardAction = {
  label: "Create dashboard",
  permission: "canCreateDashboards" as const,
  Dialog: CreateDashboardDialog,
};

export const workspaceDashboardsSidebar: RouteSidebar = {
  action: createDashboardAction,
  pinned: {
    entityType: DASHBOARDS_PIN_ENTITY_TYPE,
    useItems: useDashboardsByIds,
    getLink: (id) => ({
      path: getDashboardPath(false),
      params: { dashboardId: id },
    }),
  },
};

export const projectDashboardsSidebar: RouteSidebar = {
  action: createDashboardAction,
  pinned: {
    entityType: DASHBOARDS_PIN_ENTITY_TYPE,
    useItems: useProjectPinnedDashboards,
    getLink: (id) => ({
      path: getDashboardPath(true),
      params: { dashboardId: id },
    }),
  },
};
