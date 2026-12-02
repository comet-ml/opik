import { useCallback, useState } from "react";
import {
  useDashboardStore,
  selectRuntimeConfig,
  selectUpdateWidget,
} from "@/store/DashboardStore";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";

type UseViewVersionSwitchParams = {
  sectionId: string;
  widgetId: string;
  viewId?: string;
  version?: number;
};

export default function useViewVersionSwitch({
  sectionId,
  widgetId,
  viewId,
  version,
}: UseViewVersionSwitchParams) {
  const [pendingVersion, setPendingVersion] = useState<number | null>(null);
  const updateWidget = useDashboardStore(selectUpdateWidget);
  const runtimeConfig = useDashboardStore(selectRuntimeConfig);

  const confirm = useCallback(() => {
    if (pendingVersion === null) return;
    const widget = useDashboardStore
      .getState()
      .getSectionById(sectionId)
      ?.widgets.find((w) => w.id === widgetId);
    if (!widget) return;
    trackEvent(OpikEvent.DASHBOARD_VIEW_WIDGET_VERSION_CHANGED, {
      dashboard_id: runtimeConfig.dashboardId,
      dashboard_scope: runtimeConfig.dashboardScope,
      widget_id: widgetId,
      view_id: viewId,
      from_version: version,
      to_version: pendingVersion,
    });
    updateWidget(sectionId, widgetId, {
      config: {
        ...widget.config,
        version: pendingVersion,
        view_state: undefined,
      },
    });
    setPendingVersion(null);
  }, [
    pendingVersion,
    sectionId,
    widgetId,
    viewId,
    version,
    runtimeConfig,
    updateWidget,
  ]);

  return { pendingVersion, setPendingVersion, confirm };
}
