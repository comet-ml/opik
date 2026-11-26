import React, { memo, useCallback, useMemo, useState } from "react";
import { useShallow } from "zustand/react/shallow";
import type { View } from "opik-genui/view";

import DashboardWidget from "@/shared/Dashboard/DashboardWidget/DashboardWidget";
import {
  useDashboardStore,
  selectRuntimeConfig,
  selectReadOnly,
  selectSavedWidgetIds,
} from "@/store/DashboardStore";
import {
  DASHBOARD_SCOPE,
  DASHBOARD_TYPE,
  DashboardWidgetComponentProps,
  ViewWidgetType,
} from "@/types/dashboard";
import { calculateIntervalConfig } from "@/v2/pages-shared/traces/MetricDateRangeSelect/utils";
import { DEFAULT_DATE_PRESET } from "@/v2/pages-shared/traces/MetricDateRangeSelect/constants";
import useViewVersion from "@/api/views/useViewVersion";
import { statusOf } from "@/api/dashboards/useDashboardWidgetQuery";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import ViewWidgetActionsMenu from "./ViewWidgetActionsMenu";
import ViewWidgetContent from "./ViewWidgetContent";
import { ComputedAgo, OllieBadge } from "./ViewWidgetMeta";
import useViewHostAdapter from "./useViewHostAdapter";
import useViewStateAdapter from "./useViewStateAdapter";

const EXPECTED_ERROR_STATUSES = [403, 501];

const ViewWidget: React.FunctionComponent<DashboardWidgetComponentProps> = ({
  sectionId,
  widgetId,
  preview = false,
}) => {
  const readOnly = useDashboardStore(selectReadOnly);
  const dateRange = useDashboardStore(
    (state) => selectRuntimeConfig(state)?.dateRange ?? DEFAULT_DATE_PRESET,
  );
  const hasDateRange = useDashboardStore(
    (state) =>
      selectRuntimeConfig(state)?.dashboardType !== DASHBOARD_TYPE.EXPERIMENTS,
  );
  const { dashboardId, dashboardScope } = useDashboardStore(
    useShallow((state) => ({
      dashboardId: selectRuntimeConfig(state)?.dashboardId,
      dashboardScope: selectRuntimeConfig(state)?.dashboardScope,
    })),
  );
  const widget = useDashboardStore(
    useShallow((state) => {
      if (preview) return state.previewWidget;
      if (!sectionId || !widgetId) return null;
      const section = state.sections.find((s) => s.id === sectionId);
      return section?.widgets.find((w) => w.id === widgetId);
    }),
  );
  const savedPreviewId = useDashboardStore((state) => {
    const id = preview ? state.previewWidget?.id : undefined;
    return id && state.sections.some((s) => s.widgets.some((w) => w.id === id))
      ? id
      : undefined;
  });
  const queryWidgetId = preview ? savedPreviewId : widgetId;
  const savedWidgetIds = useDashboardStore(selectSavedWidgetIds);
  const retryNotFound =
    !savedWidgetIds ||
    !queryWidgetId ||
    !savedWidgetIds.includes(queryWidgetId);

  const config = (widget?.config ?? {}) as ViewWidgetType["config"];
  const viewId = config.view_id;
  const version = config.version;

  const [refreshKey, setRefreshKey] = useState(0);
  const refresh = useCallback(() => setRefreshKey((key) => key + 1), []);

  const { intervalStart, intervalEnd } = useMemo(
    () =>
      hasDateRange
        ? calculateIntervalConfig(dateRange)
        : { intervalStart: undefined, intervalEnd: undefined },
    [dateRange, hasDateRange],
  );

  const {
    data: viewVersion,
    isPending,
    error,
  } = useViewVersion(
    { viewId: viewId ?? "", version: version ?? 0 },
    { enabled: Boolean(viewId && version) },
  );

  const view = useMemo<View | null>(
    () =>
      viewVersion
        ? {
            type: viewVersion.type,
            engine_version: viewVersion.engine_version,
            inputs: viewVersion.inputs,
            libraries: viewVersion.libraries,
            html: viewVersion.html,
          }
        : null,
    [viewVersion],
  );

  const onError = useCallback(
    (hostError: Error) => {
      if (preview) return;
      const status = statusOf(hostError);
      if (status && EXPECTED_ERROR_STATUSES.includes(status)) return;
      if (status === 404 && retryNotFound) return;
      trackEvent(OpikEvent.DASHBOARD_VIEW_WIDGET_LOAD_FAILED, {
        dashboard_id: dashboardId,
        dashboard_scope: dashboardScope,
        widget_id: widgetId,
        view_id: viewId,
        version,
        status: status ?? null,
      });
    },
    [
      preview,
      retryNotFound,
      dashboardId,
      dashboardScope,
      widgetId,
      viewId,
      version,
    ],
  );

  const viewState = useViewStateAdapter({
    sectionId,
    widgetId,
    version,
    saved: config.view_state,
    canSave: !preview && !readOnly,
  });

  const { adapter, computedAt, isFetching, isLoadingLibraries, inputError } =
    useViewHostAdapter({
      dashboardId,
      scope: dashboardScope ?? DASHBOARD_SCOPE.WORKSPACE,
      widgetId: queryWidgetId,
      viewId,
      version,
      intervalStart,
      intervalEnd,
      retryNotFound,
      refreshKey,
      onError,
      loadState: viewState.loadState,
      saveState: viewState.saveState,
    });

  if (!widget) return null;

  const title = widget.title || widget.generatedTitle || "";

  return (
    <DashboardWidget>
      {preview ? (
        <DashboardWidget.PreviewHeader />
      ) : (
        <DashboardWidget.Header
          title={title}
          subtitle={widget.subtitle || undefined}
          readOnly={readOnly}
          titleAdornment={<OllieBadge />}
          meta={
            view && computedAt !== null ? (
              <ComputedAgo
                timestamp={computedAt}
                isFetching={isFetching}
                onRefresh={refresh}
              />
            ) : undefined
          }
          actions={
            <ViewWidgetActionsMenu
              sectionId={sectionId!}
              widgetId={widgetId!}
              widgetTitle={title}
              viewId={viewId}
              version={version}
              onRefresh={view ? refresh : undefined}
            />
          }
          dragHandle={<DashboardWidget.DragHandle />}
        />
      )}
      <DashboardWidget.Content>
        <ViewWidgetContent
          hasView={Boolean(viewId && version)}
          view={view}
          isPending={isPending}
          error={error}
          inputError={inputError}
          adapter={adapter}
          computedAt={computedAt}
          isLoadingLibraries={isLoadingLibraries}
        />
      </DashboardWidget.Content>
    </DashboardWidget>
  );
};

const arePropsEqual = (
  prev: DashboardWidgetComponentProps,
  next: DashboardWidgetComponentProps,
) => {
  if (prev.preview !== next.preview) return false;
  if (prev.preview && next.preview) return true;
  return prev.sectionId === next.sectionId && prev.widgetId === next.widgetId;
};

export default memo(ViewWidget, arePropsEqual);
