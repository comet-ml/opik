import { useMemo } from "react";
import { useQuery, UseQueryResult } from "@tanstack/react-query";
import { AxiosError } from "axios";
import api, {
  TRACES_KEY,
  TRACES_REST_ENDPOINT,
  PROJECTS_REST_ENDPOINT,
  OPTIMIZATIONS_KEY,
} from "@/api/api";
import { ProjectStats } from "@/types/assistant-sidebar";
import { generateVisibilityFilters, processFilters } from "@/lib/filters";

const VISIBILITY_FILTER_PARAMS = processFilters(
  undefined,
  generateVisibilityFilters(),
);

const FIRST_PAGE_PARAMS = { size: 1, page: 1 };

function useOnboardingCountQuery(
  key: string,
  endpoint: string,
  enabled: boolean,
  params?: Record<string, string | number>,
): UseQueryResult<number> {
  return useQuery({
    queryKey: [key, "onboarding-count", endpoint, params],
    queryFn: async ({ signal }) => {
      try {
        const { data } = await api.get(endpoint, {
          signal,
          params,
        });
        return (data.total as number) ?? 0;
      } catch (error) {
        if (error instanceof AxiosError && error.response?.status === 404) {
          return 0;
        }
        throw error;
      }
    },
    enabled,
    staleTime: 1_000,
    refetchInterval: 30_000,
  });
}

/**
 * Lightweight counts used by the assistant sidebar to understand
 * where the user is in their onboarding journey. Each query reads the
 * `total` field: the trace and experiment lists ask for one row, and
 * optimizations use their count endpoint.
 *
 * Returns `undefined` when no projectId is provided so the caller
 * can distinguish "no project" from "zero activity".
 */
export default function useProjectOnboardingStats(
  projectId: string | null | undefined,
): ProjectStats | undefined {
  const enabled = !!projectId;

  const { data: traceTotal, isFetched: tracesFetched } =
    useOnboardingCountQuery(TRACES_KEY, TRACES_REST_ENDPOINT, enabled, {
      project_id: projectId!,
      ...VISIBILITY_FILTER_PARAMS,
      ...FIRST_PAGE_PARAMS,
    });

  const { data: experimentTotal, isFetched: experimentsFetched } =
    useOnboardingCountQuery(
      "experiments",
      `${PROJECTS_REST_ENDPOINT}${projectId}/experiments`,
      enabled,
      FIRST_PAGE_PARAMS,
    );

  const { data: optimizationTotal, isFetched: optimizationsFetched } =
    useOnboardingCountQuery(
      OPTIMIZATIONS_KEY,
      `${PROJECTS_REST_ENDPOINT}${projectId}/optimizations/count`,
      enabled,
    );

  // Memoize so consumers (e.g. the bridge context) get a stable reference
  // across refetches when values haven't changed. Without this, every 30s
  // refetch re-renders the hook, returns a new object, and cascades into a
  // `context:changed` emit to the Ollie iframe — causing a visible blink.
  const stats = useMemo<ProjectStats>(
    () => ({
      traceCount: traceTotal ?? 0,
      experimentCount: experimentTotal ?? 0,
      optimizationCount: optimizationTotal ?? 0,
    }),
    [traceTotal, experimentTotal, optimizationTotal],
  );

  if (!enabled) return undefined;

  // Wait for every query's first fetch to complete (success OR error).
  // Using `isFetched` instead of `isLoading` avoids a flicker back to
  // `undefined` on each refetch when a query has errored (no cached data),
  // which would otherwise happen every 30s and cause the Ollie iframe to blink.
  if (!tracesFetched || !experimentsFetched || !optimizationsFetched) {
    return undefined;
  }

  return stats;
}
