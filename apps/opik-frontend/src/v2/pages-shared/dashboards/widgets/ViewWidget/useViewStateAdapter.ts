import { useCallback, useRef } from "react";
import { sanitizeViewState, type ViewState } from "opik-genui/view";
import { useDashboardStore, selectUpdateWidget } from "@/store/DashboardStore";

export const savedViewState = (
  saved: unknown,
  version?: number,
): ViewState | null => {
  if (!version || !saved || typeof saved !== "object") return null;
  const { version: savedVersion, state } = saved as {
    version?: unknown;
    state?: unknown;
  };
  return savedVersion === version ? sanitizeViewState(state) : null;
};

type UseViewStateAdapterParams = {
  sectionId?: string;
  widgetId?: string;
  version?: number;
  saved?: unknown;
  canSave: boolean;
};

export default function useViewStateAdapter(params: UseViewStateAdapterParams) {
  const updateWidget = useDashboardStore(selectUpdateWidget);
  const latest = useRef({ ...params, updateWidget });
  latest.current = { ...params, updateWidget };
  const session = useRef<{ version?: number; state: ViewState } | null>(null);

  const loadState = useCallback(() => {
    const { version, saved } = latest.current;
    const current = session.current;
    if (current && current.version === version) return current.state;
    return savedViewState(saved, version);
  }, []);

  const saveState = useCallback((state: ViewState) => {
    const { sectionId, widgetId, version, canSave } = latest.current;
    session.current = { version, state };
    if (!canSave || !sectionId || !widgetId || !version) return;
    const widget = useDashboardStore
      .getState()
      .getSectionById(sectionId)
      ?.widgets.find((w) => w.id === widgetId);
    if (!widget) return;
    latest.current.updateWidget(sectionId, widgetId, {
      config: { ...widget.config, view_state: { version, state } },
    });
  }, []);

  return { loadState, saveState };
}
