import {
  PROJECT_TOPICS_STATUS,
  ProjectTopics,
  TOPICS_ATTEMPT_STATUS,
} from "@/types/topics";

// The first build runs every 10 minutes, so polling shows the first topics without a reload.
const BUILDING_POLL_INTERVAL = 60_000;
// The server caches the read for 5 minutes, so polling faster finds nothing new.
const COLLECTING_POLL_INTERVAL = 5 * 60 * 1000;

export enum FIRST_BUILD {
  collecting = "collecting",
  building = "building",
  failed = "failed",
  noTopics = "no_topics",
}

export type FirstRunState = Exclude<FIRST_BUILD, FIRST_BUILD.collecting>;

const isPastThreshold = (data?: ProjectTopics) =>
  (data?.vectors_in_window ?? 0) >= (data?.min_vectors ?? 0);

export const getFirstBuild = (data?: ProjectTopics): FIRST_BUILD | null => {
  if (data?.status !== PROJECT_TOPICS_STATUS.collecting) return null;
  switch (data.attempt?.status) {
    case TOPICS_ATTEMPT_STATUS.running:
      return FIRST_BUILD.building;
    case TOPICS_ATTEMPT_STATUS.failed:
      return FIRST_BUILD.failed;
  }
  if (data.last_run_at) return FIRST_BUILD.noTopics;
  // Past the threshold the backend may still hold the run (it waits for the project's vectors), so the build steps
  // show only once a run has started. Until then the page shows the collecting progress, full past the threshold.
  return FIRST_BUILD.collecting;
};

export const getFirstBuildRefetchInterval = (data?: ProjectTopics) => {
  switch (getFirstBuild(data)) {
    case FIRST_BUILD.collecting:
      // Past the threshold the run can start any minute, so the page checks as often as during a build.
      return isPastThreshold(data)
        ? BUILDING_POLL_INTERVAL
        : COLLECTING_POLL_INTERVAL;
    // The failed state says Topics tries again on its own, so the page keeps checking.
    case FIRST_BUILD.building:
    case FIRST_BUILD.failed:
      return BUILDING_POLL_INTERVAL;
    default:
      return false;
  }
};
