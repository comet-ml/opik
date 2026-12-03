import { createEnumParam, withDefault } from "use-query-params";
import { TopicStats } from "@/types/topics";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

export const TOPICS_SORT_PARAM = withDefault(
  createEnumParam(Object.values(TOPICS_SORT)),
  TOPICS_SORT.volume,
);

type Trends = Record<string, TopicTrend>;
type Comparator = (a: TopicStats, b: TopicStats, trends: Trends) => number;

const byRank = (a: TopicStats, b: TopicStats) => a.rank - b.rank;

// Growth, by the weekly change of the share in points (see helpers/trend), largest first. Topics with no change follow
// by rank. With no change at all this is Volume.
const byGrowth: Comparator = (a, b, trends) => {
  const pointsA = trends[a.id]?.sharePoints ?? null;
  const pointsB = trends[b.id]?.sharePoints ?? null;
  if (pointsA !== null && pointsB !== null && pointsA !== pointsB) {
    return pointsB - pointsA;
  }
  if (pointsA === null && pointsB !== null) return 1;
  if (pointsA !== null && pointsB === null) return -1;
  return byRank(a, b);
};

// First seen, newest first. Topics born on the same day follow by rank.
const byFirstSeen: Comparator = (a, b) =>
  b.born.localeCompare(a.born) || byRank(a, b);

const COMPARATORS: Record<TOPICS_SORT, Comparator> = {
  [TOPICS_SORT.volume]: byRank,
  [TOPICS_SORT.growth]: byGrowth,
  [TOPICS_SORT.firstSeen]: byFirstSeen,
};

export const sortTopics = (
  topics: TopicStats[],
  sort: TOPICS_SORT,
  trends: Trends = {},
) => [...topics].sort((a, b) => COMPARATORS[sort](a, b, trends));
