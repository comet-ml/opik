import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  QueryConfig,
  VIEW_VERSION_KEY,
  VIEWS_REST_ENDPOINT,
} from "@/api/api";
import { ViewVersion } from "@/types/views";

type UseViewVersionParams = {
  viewId: string;
  version: number;
};

const getViewVersion = async (
  { signal }: QueryFunctionContext,
  { viewId, version }: UseViewVersionParams,
) => {
  const { data } = await api.get<ViewVersion>(
    `${VIEWS_REST_ENDPOINT}${viewId}/versions/${version}`,
    { signal },
  );
  return data;
};

export default function useViewVersion(
  params: UseViewVersionParams,
  options?: QueryConfig<ViewVersion>,
) {
  return useQuery({
    queryKey: [VIEW_VERSION_KEY, params],
    queryFn: (context) => getViewVersion(context, params),
    staleTime: Infinity,
    ...options,
  });
}
