import { useEffect } from "react";
import useLocalStorageState from "use-local-storage-state";
import { ProjectTopics } from "@/types/topics";
import {
  FIRST_BUILD,
  getFirstBuild,
} from "@/v2/pages/TopicsPage/helpers/firstBuild";

// When this browser first saw the project's first build running, so a reload resumes the same step. Cleared once the
// read shows any other state.
const useFirstBuildStart = (projectId: string, data?: ProjectTopics) => {
  const [startedAt, setStartedAt, { removeItem }] =
    useLocalStorageState<number>(`topics-first-build-start:${projectId}`);
  const isBuilding = data
    ? getFirstBuild(data) === FIRST_BUILD.building
    : undefined;

  useEffect(() => {
    if (isBuilding && startedAt === undefined) setStartedAt(Date.now());
    if (isBuilding === false && startedAt !== undefined) removeItem();
  }, [isBuilding, startedAt, setStartedAt, removeItem]);

  return startedAt;
};

export default useFirstBuildStart;
