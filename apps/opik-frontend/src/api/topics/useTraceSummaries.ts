import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  QueryConfig,
  TOPICS_REST_ENDPOINT,
  TRACE_SUMMARIES_KEY,
} from "@/api/api";
import { TraceSummary } from "@/types/topics";
import { TOPICS_STALE_TIME } from "@/constants/topics";
import {
  getProjectTopicsRetryDelay,
  shouldRetryProjectTopics,
} from "@/api/topics/useProjectTopics";

type UseTraceSummariesParams = {
  projectId: string;
  // At most 20, the API's limit.
  traceIds: string[];
};

const getTraceSummaries = async (
  { signal }: QueryFunctionContext,
  { projectId, traceIds }: UseTraceSummariesParams,
) => {
  const { data } = await api.get<{ summaries: TraceSummary[] }>(
    `${TOPICS_REST_ENDPOINT}/trace-summaries`,
    {
      signal,
      params: { project_id: projectId, trace_ids: JSON.stringify(traceIds) },
    },
  );

  return data.summaries;
};

// A trace with no stored summary is not in the answer.
export default function useTraceSummaries(
  params: UseTraceSummariesParams,
  options?: QueryConfig<TraceSummary[]>,
) {
  return useQuery({
    queryKey: [TRACE_SUMMARIES_KEY, params],
    queryFn: (context) => getTraceSummaries(context, params),
    staleTime: TOPICS_STALE_TIME,
    refetchOnWindowFocus: false,
    retry: shouldRetryProjectTopics,
    retryDelay: getProjectTopicsRetryDelay,
    ...options,
    enabled: (options?.enabled ?? true) && params.traceIds.length > 0,
  });
}
