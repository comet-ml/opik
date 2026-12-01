import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import omit from "lodash/omit";
import type { HostAdapter } from "opik-genui/ViewHost";
import type { Library, ViewData } from "opik-genui/view";
import vegaUrl from "opik-genui/libraries/vega.js?url";
import tableUrl from "opik-genui/libraries/table.js?url";

import { useTheme } from "@/contexts/theme-provider";
import { THEME_MODE } from "@/constants/theme";
import { DASHBOARD_SCOPE } from "@/types/dashboard";
import {
  dashboardWidgetQueryRetry,
  dashboardWidgetQueryRetryDelay,
  getDashboardWidgetQuery,
  statusOf,
} from "@/api/dashboards/useDashboardWidgetQuery";

export const VIEW_WIDGET_INPUT_KEY = "view-widget-input";

const LIBRARY_URLS: Record<Library, string> = {
  vega: vegaUrl,
  table: tableUrl,
};

const INPUT_ERRORS: Record<number, { title: string; message: string }> = {
  403: {
    title: "Data is masked",
    message:
      "Views from custom queries can't be shown while your data is masked",
  },
  404: {
    title: "Data not found",
    message: "This view's data was not found. Ask Ollie to create it again",
  },
  501: {
    title: "Charts unavailable",
    message: "Custom charts are turned off for this workspace",
  },
};

export type ViewInputError = Error & { status?: number; title: string };

const toInputError = (error: unknown): ViewInputError => {
  const status = statusOf(error);
  const known = INPUT_ERRORS[status ?? 0];
  const message =
    known?.message ?? (error instanceof Error ? error.message : String(error));
  return Object.assign(new Error(message), {
    status,
    title: known?.title ?? "Query failed",
  });
};

const loadLibrary = async (name: Library) => {
  const response = await fetch(LIBRARY_URLS[name]);
  if (!response.ok) throw new Error(`The ${name} library failed to load`);
  return response.text();
};

const libraryTexts = new Map<Library, Promise<string>>();

export const fetchLibrary = (name: Library) => {
  let text = libraryTexts.get(name);
  if (!text) {
    text = loadLibrary(name);
    text.catch(() => libraryTexts.delete(name));
    libraryTexts.set(name, text);
  }
  return text;
};

type UseViewHostAdapterParams = {
  dashboardId?: string;
  scope: DASHBOARD_SCOPE;
  widgetId?: string;
  viewId?: string;
  version?: number;
  intervalStart?: string;
  intervalEnd?: string;
  retryNotFound: boolean;
  refreshKey: number;
  onError?: (error: Error) => void;
  loadState?: HostAdapter["loadState"];
  saveState?: HostAdapter["saveState"];
};

export default function useViewHostAdapter({
  dashboardId,
  scope,
  widgetId,
  viewId,
  version,
  intervalStart,
  intervalEnd,
  retryNotFound,
  refreshKey,
  onError,
  loadState,
  saveState,
}: UseViewHostAdapterParams) {
  const queryClient = useQueryClient();
  const { themeMode } = useTheme();
  const [computedAt, setComputedAt] = useState<number | null>(null);
  const [pending, setPending] = useState(0);
  const [pendingLibraries, setPendingLibraries] = useState(0);
  const [inputError, setInputError] = useState<ViewInputError | null>(null);
  const loadedData = useRef<ViewData>({});
  const currentFetchInput = useRef<HostAdapter["fetchInput"] | null>(null);
  const getLoadedData = useCallback(() => loadedData.current, []);

  const fetchInput = useMemo(() => {
    const fetchCurrentInput = async (name: string) => {
      if (!dashboardId || !widgetId)
        throw new Error("Save the dashboard to load this view's data");
      const params = {
        dashboardId,
        scope,
        widgetId,
        intervalStart,
        intervalEnd,
        input: name,
      };
      const isCurrent = () => currentFetchInput.current === fetchCurrentInput;
      setPending((count) => count + 1);
      loadedData.current = omit(loadedData.current, name);
      try {
        const rows = await queryClient.fetchQuery({
          queryKey: [
            VIEW_WIDGET_INPUT_KEY,
            { ...params, viewId, version, refreshKey },
          ],
          queryFn: ({ signal }) => getDashboardWidgetQuery({ signal }, params),
          retry: dashboardWidgetQueryRetry(retryNotFound),
          retryDelay: dashboardWidgetQueryRetryDelay,
        });
        if (isCurrent()) {
          setComputedAt(Date.now());
          loadedData.current = { ...loadedData.current, [name]: rows };
        }
        return rows;
      } catch (error) {
        const inputError = toInputError(error);
        if (isCurrent()) setInputError(inputError);
        throw inputError;
      } finally {
        setPending((count) => count - 1);
      }
    };
    return fetchCurrentInput;
  }, [
    queryClient,
    dashboardId,
    scope,
    widgetId,
    viewId,
    version,
    intervalStart,
    intervalEnd,
    retryNotFound,
    refreshKey,
  ]);
  currentFetchInput.current = fetchInput;

  const loadLibrary = useCallback(async (name: Library) => {
    setPendingLibraries((count) => count + 1);
    try {
      return await fetchLibrary(name);
    } finally {
      setPendingLibraries((count) => count - 1);
    }
  }, []);

  useEffect(() => setInputError(null), [fetchInput]);
  useEffect(() => {
    setComputedAt(null);
    loadedData.current = {};
  }, [viewId, version]);

  const theme = themeMode === THEME_MODE.DARK ? "dark" : "light";

  const adapter = useMemo<HostAdapter>(
    () => ({
      fetchInput,
      fetchLibrary: loadLibrary,
      theme,
      onError,
      loadState,
      saveState,
      fill: true,
    }),
    [fetchInput, loadLibrary, theme, onError, loadState, saveState],
  );

  return {
    adapter,
    getLoadedData,
    computedAt,
    isFetching: pending > 0,
    isLoadingLibraries: pendingLibraries > 0,
    inputError,
  };
}
