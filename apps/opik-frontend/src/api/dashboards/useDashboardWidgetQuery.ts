import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import { AxiosError } from "axios";
import api, {
  DASHBOARDS_REST_ENDPOINT,
  INSIGHTS_VIEWS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { DASHBOARD_SCOPE } from "@/types/dashboard";

export type DashboardWidgetQueryParams = {
  dashboardId: string;
  scope: DASHBOARD_SCOPE;
  widgetId: string;
  intervalStart?: string;
  intervalEnd?: string;
  queryId?: string;
  input?: string;
  version?: number;
};

type AnalyticsQueryResponse = {
  results: Record<string, unknown>[];
};

type ErrorBody = { message?: string; errors?: string[] };

// Retried: a widget added or duplicated in this browser 404s until the next autosave (only retried while the widget
// isn't saved), and a dashboard loading more widgets than the workspace's concurrent-query cap gets 429 until earlier
// widgets finish. A 429 is retried for about a minute, at most 5s apart and jittered so waiting widgets spread out.
const RETRIES_BY_STATUS: Record<number, number> = { 404: 3, 429: 12 };
const MAX_429_RETRY_DELAY_MS = 5000;

export const statusOf = (error: unknown) =>
  (error as { status?: number } | null)?.status ??
  (error as AxiosError | null)?.response?.status;

export const dashboardWidgetQueryRetryDelay = (
  attempt: number,
  error: unknown,
) =>
  statusOf(error) === 429
    ? Math.min(1000 * 2 ** attempt, MAX_429_RETRY_DELAY_MS) +
      Math.random() * 1000
    : Math.min(1000 * 2 ** attempt, 30000);

export const getDashboardWidgetQuery = async (
  { signal }: Pick<QueryFunctionContext, "signal">,
  {
    dashboardId,
    scope,
    widgetId,
    intervalStart,
    intervalEnd,
    input,
    version,
  }: DashboardWidgetQueryParams,
) => {
  const base =
    scope === DASHBOARD_SCOPE.INSIGHTS
      ? INSIGHTS_VIEWS_REST_ENDPOINT
      : DASHBOARDS_REST_ENDPOINT;

  try {
    const { data } = await api.post<AnalyticsQueryResponse>(
      `${base}${dashboardId}/widgets/${widgetId}/query`,
      {
        interval_start: intervalStart ?? null,
        interval_end: intervalEnd ?? null,
        ...(input ? { input } : {}),
        ...(version ? { version } : {}),
      },
      { signal },
    );
    return data.results ?? [];
  } catch (error) {
    const body = (error as AxiosError<ErrorBody>).response?.data;
    const message = body?.errors?.join("; ") || body?.message;
    if (message) {
      throw Object.assign(new Error(message), {
        status: (error as AxiosError).response?.status,
      });
    }
    throw error;
  }
};

export const dashboardWidgetQueryRetry =
  (retryNotFound: boolean) => (failureCount: number, error: unknown) => {
    const status = statusOf(error);
    if (status === 404 && !retryNotFound) return false;
    return failureCount < (RETRIES_BY_STATUS[status ?? 0] ?? 0);
  };

export default function useDashboardWidgetQuery(
  params: DashboardWidgetQueryParams,
  {
    retryNotFound = true,
    ...options
  }: QueryConfig<Record<string, unknown>[]> & { retryNotFound?: boolean } = {},
) {
  return useQuery({
    queryKey: ["dashboard-widget-query", params],
    queryFn: (context) => getDashboardWidgetQuery(context, params),
    retry: dashboardWidgetQueryRetry(retryNotFound),
    retryDelay: dashboardWidgetQueryRetryDelay,
    ...options,
  });
}
