import minBy from "lodash/minBy";
import { TopicStats } from "@/types/topics";

// The topic in the URL when it is on the map, else the first by rank.
export const pickSelectedTopic = (
  topics: TopicStats[],
  topicId?: string | null,
): TopicStats | undefined =>
  topics.find((topic) => topic.id === topicId) ?? minBy(topics, "rank");
