import { QueryFunctionContext } from "@tanstack/react-query";
import api, { INSIGHTS_VIEWS_REST_ENDPOINT } from "@/api/api";
import { Dashboard } from "@/types/dashboard";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";

export const getInsightsViewsByIds = async (
  { signal }: QueryFunctionContext,
  workspaceName: string,
  ids: string[],
) => {
  const requestedIds = ids.slice(0, MAX_DASHBOARD_PINS);
  const { data } = await api.get<{ content: Dashboard[] }>(
    INSIGHTS_VIEWS_REST_ENDPOINT,
    {
      signal,
      params: {
        workspace_name: workspaceName,
        insights_view_ids: JSON.stringify(requestedIds),
        page: 1,
        size: requestedIds.length,
      },
    },
  );

  return data.content;
};
