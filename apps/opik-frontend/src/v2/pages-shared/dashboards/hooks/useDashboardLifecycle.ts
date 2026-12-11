import { useEffect } from "react";

import {
  useDashboardStore,
  selectSetWidgetResolver,
  selectClearDashboard,
  selectSetReadOnly,
} from "@/store/DashboardStore";
import { widgetResolver } from "@/v2/pages-shared/dashboards/widgets/widgetRegistry";
import {
  useDashboardPersistence,
  DashboardSaveStatus,
} from "./useDashboardPersistence";
import { Dashboard, DASHBOARD_SCOPE } from "@/types/dashboard";
import useViewWidgetArtifact from "@/v2/pages-shared/dashboards/widgets/ViewWidget/useViewWidgetArtifact";

interface UseDashboardLifecycleParams {
  dashboardId: string | null;
  enabled?: boolean;
  scope?: DASHBOARD_SCOPE;
  readOnly?: boolean;
}

interface UseDashboardLifecycleReturn {
  dashboard: Dashboard | undefined;
  isPending: boolean;
  saveStatus: DashboardSaveStatus;
}

export const useDashboardLifecycle = ({
  dashboardId,
  enabled = true,
  scope,
  readOnly = false,
}: UseDashboardLifecycleParams): UseDashboardLifecycleReturn => {
  const loadDashboardFromBackend = useDashboardStore(
    (state) => state.loadDashboardFromBackend,
  );
  const clearDashboard = useDashboardStore(selectClearDashboard);
  const setWidgetResolver = useDashboardStore(selectSetWidgetResolver);
  const setReadOnly = useDashboardStore(selectSetReadOnly);

  const { dashboard, isPending, resolvedConfig, saveStatus } =
    useDashboardPersistence({
      dashboardId: dashboardId || "",
      enabled: Boolean(dashboardId) && enabled,
      scope,
    });

  useEffect(() => {
    if (!resolvedConfig) return;
    loadDashboardFromBackend(resolvedConfig);
    setReadOnly(readOnly);

    return () => {
      clearDashboard();
    };
  }, [
    resolvedConfig,
    readOnly,
    loadDashboardFromBackend,
    setReadOnly,
    clearDashboard,
  ]);

  useEffect(() => {
    setWidgetResolver(widgetResolver);
    return () => setWidgetResolver(null);
  }, [setWidgetResolver]);

  useViewWidgetArtifact(enabled && !readOnly);

  return { dashboard, isPending, saveStatus };
};
