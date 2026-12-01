import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import { AxiosError } from "axios";
import api, {
  PROJECT_TOPICS_KEY,
  QueryConfig,
  TOPICS_REST_ENDPOINT,
} from "@/api/api";
import { ProjectTopics } from "@/types/topics";

type UseProjectTopicsParams = {
  projectId: string;
};

// Only a 503 is retried: the counts read hit a limit and the backend says when to come back (Retry-After). Every
// other status is final.
const MAX_RETRIES = 3;
const DEFAULT_RETRY_DELAY_MS = 5000;
// A large Retry-After would leave the read pending with no feedback.
const MAX_RETRY_DELAY_MS = 30_000;

const getStatus = (error: unknown) => (error as AxiosError).response?.status;

export const shouldRetryProjectTopics = (
  failureCount: number,
  error: unknown,
) => getStatus(error) === 503 && failureCount < MAX_RETRIES;

export const getProjectTopicsRetryDelay = (
  _failureCount: number,
  error: unknown,
) => {
  const seconds = Number(
    (error as AxiosError).response?.headers?.["retry-after"],
  );
  return Number.isFinite(seconds) && seconds >= 0
    ? Math.min(seconds * 1000, MAX_RETRY_DELAY_MS)
    : DEFAULT_RETRY_DELAY_MS;
};

const getProjectTopics = async (
  { signal }: QueryFunctionContext,
  { projectId }: UseProjectTopicsParams,
) => {
  const { data } = await api.get<ProjectTopics>(TOPICS_REST_ENDPOINT, {
    signal,
    params: { project_id: projectId },
  });

  return data;
};

export default function useProjectTopics(
  params: UseProjectTopicsParams,
  options?: QueryConfig<ProjectTopics>,
) {
  return useQuery({
    queryKey: [PROJECT_TOPICS_KEY, params],
    queryFn: (context) => getProjectTopics(context, params),
    staleTime: 5 * 60 * 1000,
    refetchOnWindowFocus: false,
    retry: shouldRetryProjectTopics,
    retryDelay: getProjectTopicsRetryDelay,
    ...options,
    enabled: (options?.enabled ?? true) && Boolean(params.projectId),
  });
}
