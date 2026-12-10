import { DASHBOARD_SCOPE } from "@/types/dashboard";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";

type DashboardCreatedSource = "blank" | "clone";

export const trackDashboardCreated = ({
  dashboardId,
  source,
  scope,
  projectId,
}: {
  dashboardId?: string;
  source: DashboardCreatedSource;
  scope: DASHBOARD_SCOPE;
  projectId?: string | null;
}) =>
  trackEvent(OpikEvent.DASHBOARD_CREATED, {
    dashboard_id: dashboardId,
    source,
    dashboard_scope: scope,
    project_id: projectId ?? undefined,
  });
