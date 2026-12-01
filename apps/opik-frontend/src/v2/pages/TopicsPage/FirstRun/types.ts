import { ProjectTopics } from "@/types/topics";

export type FirstRunContentProps = {
  data: ProjectTopics;
  // When this browser first saw the build running (ms).
  buildStartedAt?: number;
};
