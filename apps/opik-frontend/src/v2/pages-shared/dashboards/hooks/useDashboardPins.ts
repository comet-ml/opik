import { useCallback } from "react";
import usePinnedEntities from "@/hooks/usePinnedEntities";
import {
  DASHBOARDS_PIN_ENTITY_TYPE,
  MAX_DASHBOARD_PINS,
} from "@/lib/dashboard/utils";
import { useToast } from "@/ui/use-toast";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { DASHBOARD_SCOPE } from "@/types/dashboard";

type PinSource = "table" | "page";

const useDashboardPins = (projectId?: string) => {
  const { ids, isPinned, pin, unpin } = usePinnedEntities(
    DASHBOARDS_PIN_ENTITY_TYPE,
    projectId,
  );
  const { toast } = useToast();

  const track = useCallback(
    (
      event: Parameters<typeof trackEvent>[0],
      dashboardId: string,
      source: PinSource,
    ) =>
      trackEvent(event, {
        dashboard_id: dashboardId,
        dashboard_scope: projectId
          ? DASHBOARD_SCOPE.INSIGHTS
          : DASHBOARD_SCOPE.WORKSPACE,
        project_id: projectId,
        source,
      }),
    [projectId],
  );

  const pinDashboard = useCallback(
    (dashboardId: string, source: PinSource) => {
      if (ids.includes(dashboardId)) return;
      if (ids.length >= MAX_DASHBOARD_PINS) {
        toast({
          title: `You can pin up to ${MAX_DASHBOARD_PINS} dashboards`,
          description: "Unpin a dashboard to pin another one.",
        });
        return;
      }
      pin(dashboardId, MAX_DASHBOARD_PINS);
      track(OpikEvent.DASHBOARD_PINNED, dashboardId, source);
    },
    [ids, pin, track, toast],
  );

  const unpinDashboard = useCallback(
    (dashboardId: string, source: PinSource) => {
      unpin(dashboardId);
      track(OpikEvent.DASHBOARD_UNPINNED, dashboardId, source);
    },
    [unpin, track],
  );

  const forget = useCallback(
    (dashboardIds: string[]) => dashboardIds.forEach(unpin),
    [unpin],
  );

  return {
    ids,
    isPinned,
    pin: pinDashboard,
    unpin: unpinDashboard,
    forget,
  };
};

export default useDashboardPins;
