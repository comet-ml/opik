import isInteger from "lodash/isInteger";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import useOllieArtifact from "@/hooks/useOllieArtifact";
import { useDashboardStore } from "@/store/DashboardStore";
import { ArtifactProposal, ArtifactRejection } from "@/types/assistant-sidebar";
import { WIDGET_TYPE } from "@/types/dashboard";

export const VIEW_ARTIFACT = "view";

type ViewWidgetTarget = {
  kind: "dashboard_widget";
  dashboardId: string;
  widgetId: string;
};

type ViewVersionPayload = {
  view_id: string;
  version: number;
};

const isTarget = (value: unknown): value is ViewWidgetTarget =>
  isPlainObject(value) &&
  (value as ViewWidgetTarget).kind === "dashboard_widget" &&
  isString((value as ViewWidgetTarget).dashboardId) &&
  isString((value as ViewWidgetTarget).widgetId);

const isPayload = (value: unknown): value is ViewVersionPayload =>
  isPlainObject(value) &&
  isString((value as ViewVersionPayload).view_id) &&
  isInteger((value as ViewVersionPayload).version) &&
  (value as ViewVersionPayload).version >= 1;

export const applyViewVersion = ({
  target,
  payload,
}: ArtifactProposal): ArtifactRejection | null => {
  if (!isTarget(target) || !isPayload(payload)) return "invalid";
  const state = useDashboardStore.getState();
  if (target.dashboardId !== state.runtimeConfig?.dashboardId) {
    return "target_mismatch";
  }
  const section = state.sections.find((s) =>
    s.widgets.some((w) => w.id === target.widgetId),
  );
  const widget = section?.widgets.find((w) => w.id === target.widgetId);
  if (
    !section ||
    !widget ||
    widget.type !== WIDGET_TYPE.VIEW ||
    widget.config?.view_id !== payload.view_id
  ) {
    return "target_mismatch";
  }
  state.updateWidget(section.id, widget.id, {
    config: {
      ...widget.config,
      version: payload.version,
      view_state: undefined,
    },
  });
  return null;
};

export default function useViewWidgetArtifact(enabled: boolean) {
  useOllieArtifact(VIEW_ARTIFACT, applyViewVersion, enabled);
}
