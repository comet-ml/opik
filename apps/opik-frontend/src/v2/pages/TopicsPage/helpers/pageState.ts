import { PROJECT_TOPICS_STATUS, ProjectTopics } from "@/types/topics";
import { MIN_TRACES_FOR_MAP } from "@/v2/pages/TopicsPage/constants";
import {
  FIRST_BUILD,
  getFirstBuild,
} from "@/v2/pages/TopicsPage/helpers/firstBuild";

export enum TOPICS_PAGE_STATE {
  loading = "loading",
  notFound = "not_found",
  loadError = "load_error",
  tooLarge = "too_large",
  collecting = "collecting",
  firstRun = "first_run",
  lowTraffic = "low_traffic",
  emptyWindow = "empty_window",
  ready = "ready",
}

export type TopicsNoDataState =
  | TOPICS_PAGE_STATE.loading
  | TOPICS_PAGE_STATE.notFound
  | TOPICS_PAGE_STATE.loadError;

export type TopicsDataState = Exclude<TOPICS_PAGE_STATE, TopicsNoDataState>;

export type TopicsPageState =
  | { state: TopicsNoDataState }
  | { state: TopicsDataState; data: ProjectTopics };

const getDataState = (data: ProjectTopics): TopicsDataState => {
  // A read hit the backend's size guard: final, a retry reads the same project.
  if (data.status === PROJECT_TOPICS_STATUS.too_large) {
    return TOPICS_PAGE_STATE.tooLarge;
  }
  const firstBuild = getFirstBuild(data);
  if (firstBuild === FIRST_BUILD.collecting) {
    return TOPICS_PAGE_STATE.collecting;
  }
  if (firstBuild) return TOPICS_PAGE_STATE.firstRun;
  if ((data.total_traces ?? 0) < MIN_TRACES_FOR_MAP) {
    return TOPICS_PAGE_STATE.lowTraffic;
  }
  // A live topic with zero traces can show for up to one day, until the night retires it.
  if (!data.topics.some((topic) => topic.count > 0)) {
    return TOPICS_PAGE_STATE.emptyWindow;
  }
  return TOPICS_PAGE_STATE.ready;
};

// The page shows the map. The sidebar's Ready tag and the seen mark follow this, so they never point at an empty state.
export const hasTopicsMap = (data?: ProjectTopics) =>
  data?.status === PROJECT_TOPICS_STATUS.ready &&
  getDataState(data) === TOPICS_PAGE_STATE.ready;

export const getTopicsPageState = (
  data: ProjectTopics | undefined,
  httpStatus: number | undefined,
  isPending: boolean,
): TopicsPageState => {
  if (isPending) return { state: TOPICS_PAGE_STATE.loading };
  if (httpStatus === 404) return { state: TOPICS_PAGE_STATE.notFound };
  // A failed refetch keeps the topics already shown; the toast tells about it.
  if (!data) return { state: TOPICS_PAGE_STATE.loadError };
  return { state: getDataState(data), data };
};
