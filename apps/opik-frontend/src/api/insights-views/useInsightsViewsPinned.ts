import {
  QueryFunctionContext,
  keepPreviousData,
  useQuery,
} from "@tanstack/react-query";
import api, {
  INSIGHTS_VIEWS_KEY,
  INSIGHTS_VIEWS_REST_ENDPOINT,
} from "@/api/api";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";

type PinnedInsightsView = {
  id: string;
  name: string;
};

type PinnedInsightsViews = {
  pinned: PinnedInsightsView[];
  defaults: PinnedInsightsView[];
};

type UseInsightsViewsPinnedParams = {
  projectId?: string;
  ids: string[];
};

const getInsightsViewsPinned = async (
  { signal }: QueryFunctionContext,
  { projectId, ids }: UseInsightsViewsPinnedParams,
) => {
  const requestedIds = ids.slice(0, MAX_DASHBOARD_PINS);
  const { data } = await api.get<PinnedInsightsViews>(
    `${INSIGHTS_VIEWS_REST_ENDPOINT}pinned`,
    {
      signal,
      params: {
        project_id: projectId,
        ...(requestedIds.length > 0 && {
          insights_view_ids: JSON.stringify(requestedIds),
        }),
      },
    },
  );

  return data;
};

const useInsightsViewsPinned = (params: UseInsightsViewsPinnedParams) => {
  const workspaceName = useActiveWorkspaceName();

  return useQuery({
    queryKey: [INSIGHTS_VIEWS_KEY, "pinned", { workspaceName, ...params }],
    queryFn: (context) => getInsightsViewsPinned(context, params),
    enabled: Boolean(params.projectId),
    placeholderData: keepPreviousData,
  });
};

export default useInsightsViewsPinned;
