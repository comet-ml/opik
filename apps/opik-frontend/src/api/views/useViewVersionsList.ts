import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  QueryConfig,
  VIEW_VERSIONS_KEY,
  VIEWS_REST_ENDPOINT,
} from "@/api/api";
import { ViewVersionPage } from "@/types/views";

type UseViewVersionsListParams = {
  viewId: string;
  page: number;
  size: number;
};

const getViewVersionsList = async (
  { signal }: QueryFunctionContext,
  { viewId, page, size }: UseViewVersionsListParams,
) => {
  const { data } = await api.get<ViewVersionPage>(
    `${VIEWS_REST_ENDPOINT}${viewId}/versions`,
    { signal, params: { page, size } },
  );
  return data;
};

export default function useViewVersionsList(
  params: UseViewVersionsListParams,
  options?: QueryConfig<ViewVersionPage>,
) {
  return useQuery({
    queryKey: [VIEW_VERSIONS_KEY, params],
    queryFn: (context) => getViewVersionsList(context, params),
    ...options,
  });
}
