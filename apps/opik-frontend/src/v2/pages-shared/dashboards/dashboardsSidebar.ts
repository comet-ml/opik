import { useMemo } from "react";
import { keepPreviousData } from "@tanstack/react-query";
import { RouteSidebar } from "@/types/sidebar";
import {
  DASHBOARDS_PIN_ENTITY_TYPE,
  MAX_DASHBOARD_PINS,
  getDashboardPath,
} from "@/lib/dashboard/utils";
import useDashboardsList from "@/api/dashboards/useDashboardsList";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useProjectPinnedDashboards from "@/v2/pages-shared/dashboards/hooks/useProjectPinnedDashboards";
import CreateDashboardDialog from "@/v2/pages-shared/dashboards/CreateDashboardDialog/CreateDashboardDialog";

const useWorkspacePinnedDashboards = (ids: string[]) => {
  const workspaceName = useActiveWorkspaceName();
  const requestedIds = useMemo(() => ids.slice(0, MAX_DASHBOARD_PINS), [ids]);
  const { data } = useDashboardsList(
    {
      workspaceName,
      ids: requestedIds,
      page: 1,
      size: requestedIds.length,
    },
    { enabled: requestedIds.length > 0, placeholderData: keepPreviousData },
  );

  return useMemo(
    () =>
      ids.flatMap(
        (id) => data?.content.find((dashboard) => dashboard.id === id) ?? [],
      ),
    [ids, data],
  );
};

const createDashboardAction = {
  label: "Create dashboard",
  permission: "canCreateDashboards" as const,
  Dialog: CreateDashboardDialog,
};

export const workspaceDashboardsSidebar: RouteSidebar = {
  action: createDashboardAction,
  pinned: {
    entityType: DASHBOARDS_PIN_ENTITY_TYPE,
    useItems: useWorkspacePinnedDashboards,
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
