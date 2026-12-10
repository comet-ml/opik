import { useMemo } from "react";
import {
  QueryFunctionContext,
  keepPreviousData,
  useQuery,
} from "@tanstack/react-query";
import api, { DASHBOARDS_KEY, DASHBOARDS_REST_ENDPOINT } from "@/api/api";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { Dashboard } from "@/types/dashboard";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";

export const getDashboardsByIds = async (
  { signal }: QueryFunctionContext,
  workspaceName: string,
  ids: string[],
) => {
  const requestedIds = ids.slice(0, MAX_DASHBOARD_PINS);
  const { data } = await api.get<{ content: Dashboard[] }>(
    DASHBOARDS_REST_ENDPOINT,
    {
      signal,
      params: {
        workspace_name: workspaceName,
        dashboard_ids: JSON.stringify(requestedIds),
        page: 1,
        size: requestedIds.length,
      },
    },
  );

  return data.content;
};

const useDashboardsByIds = (ids: string[]) => {
  const workspaceName = useActiveWorkspaceName();
  const { data } = useQuery({
    queryKey: [DASHBOARDS_KEY, { workspaceName, ids }],
    queryFn: (context) => getDashboardsByIds(context, workspaceName, ids),
    enabled: ids.length > 0,
    placeholderData: keepPreviousData,
  });

  return useMemo(
    () =>
      ids.flatMap((id) => data?.find((dashboard) => dashboard.id === id) ?? []),
    [ids, data],
  );
};

export default useDashboardsByIds;
