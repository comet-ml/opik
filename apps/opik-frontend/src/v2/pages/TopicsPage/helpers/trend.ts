import sum from "lodash/sum";
import { ProjectTopics, TopicDayCount } from "@/types/topics";

// The weekly change compares the last 7 full UTC days with the 7 days before them. The series is oldest first with
// today last (the read API's contract), so both weeks are positions from its end. Today is still filling in, so it is
// in neither.
const TREND_DAYS = 7;
// Under this many traces in the two weeks together, a change in points says little.
const MIN_TRACES_TO_COMPARE = 20;

const lastWeek = <T>(items: T[]) => items.slice(-(TREND_DAYS + 1), -1);
const weekBefore = <T>(items: T[]) =>
  items.slice(-(2 * TREND_DAYS + 1), -(TREND_DAYS + 1));

// Why a topic shows no weekly change. The panel says it instead of a value.
export enum NO_CHANGE_REASON {
  // The project has no earlier 7 days to compare with, or the topic is younger than 14 days and not new.
  tooYoung = "too_young",
  noRecentTraces = "no_recent_traces",
  newTopic = "new_topic",
  // The topic has fewer than MIN_TRACES_TO_COMPARE traces in the two weeks.
  tooFewTraces = "too_few_traces",
}

export type TopicTrend = {
  // The share's change in points, last 7 days against the 7 before: 0.7 is 0.7 points. null when there is nothing to
  // compare with; noChange says why.
  sharePoints: number | null;
  noChange: NO_CHANGE_REASON | null;
};

// The project's side of every topic's trend, the same for all its topics.
export type ProjectTrendWindow = {
  // The earlier week's first day; a topic born after it has no full earlier week.
  beforeFrom: string | null;
  total: number;
  totalBefore: number;
  noChange: NO_CHANGE_REASON | null;
};

const getDayTotals = (
  data: Pick<ProjectTopics, "topics" | "other">,
): number[] =>
  [...data.topics, ...(data.other ? [data.other] : [])].reduce<number[]>(
    (acc, { series }) => {
      series.forEach(({ count }, i) => {
        acc[i] = (acc[i] ?? 0) + count;
      });
      return acc;
    },
    [],
  );

type ProjectTrendWindowParams = {
  days: string[];
  dayTotals: number[];
  // The first day with a labelled trace; earlier days are 0 because nothing was labelled yet.
  labelledFrom?: string;
};

export const getProjectTrendWindow = ({
  days,
  dayTotals,
  labelledFrom,
}: ProjectTrendWindowParams): ProjectTrendWindow => {
  // The read API may send a shorter window: with fewer than 15 days there is no earlier week.
  const beforeFrom =
    days.length >= 2 * TREND_DAYS + 1 ? days.at(-(2 * TREND_DAYS + 1))! : null;
  const total = sum(lastWeek(dayTotals));
  const totalBefore = sum(weekBefore(dayTotals));
  const noChange =
    beforeFrom === null ||
    (labelledFrom && labelledFrom > beforeFrom) ||
    totalBefore === 0
      ? NO_CHANGE_REASON.tooYoung
      : total === 0
        ? NO_CHANGE_REASON.noRecentTraces
        : null;
  return { beforeFrom, total, totalBefore, noChange };
};

const withoutChange = (reason: NO_CHANGE_REASON): TopicTrend => ({
  sharePoints: null,
  noChange: reason,
});

type TopicTrendParams = {
  series: TopicDayCount[];
  born: string;
  // Born after the project's first build, in the last 7 days (the read API's is_new).
  isNew?: boolean;
};

export const getTopicTrend = (
  { series, born, isNew = false }: TopicTrendParams,
  window: ProjectTrendWindow,
): TopicTrend => {
  if (window.noChange) return withoutChange(window.noChange);
  if (born > window.beforeFrom!) {
    return withoutChange(
      isNew ? NO_CHANGE_REASON.newTopic : NO_CHANGE_REASON.tooYoung,
    );
  }

  const counts = series.map(({ count }) => count);
  const count = sum(lastWeek(counts));
  const countBefore = sum(weekBefore(counts));
  if (count + countBefore < MIN_TRACES_TO_COMPARE) {
    return withoutChange(NO_CHANGE_REASON.tooFewTraces);
  }

  return {
    sharePoints:
      (count / window.total - countBefore / window.totalBefore) * 100,
    noChange: null,
  };
};

const getDays = (series: TopicDayCount[] = []) => series.map(({ day }) => day);

export const getTopicTrends = (
  data: Pick<ProjectTopics, "topics" | "other" | "labelled_from">,
): Record<string, TopicTrend> => {
  const window = getProjectTrendWindow({
    days: getDays((data.topics[0] ?? data.other)?.series),
    dayTotals: getDayTotals(data),
    labelledFrom: data.labelled_from,
  });
  return data.topics.reduce<Record<string, TopicTrend>>((acc, topic) => {
    acc[topic.id] = getTopicTrend(
      { series: topic.series, born: topic.born, isNew: topic.is_new },
      window,
    );
    return acc;
  }, {});
};

// The project has gone quiet: no traces in the last 7 full days and none today. The day of its last trace in the
// window, or null when it has traces in that time (or none in the whole window).
export const getQuietSince = (dayTotals: number[], days: string[]) => {
  if (sum(dayTotals.slice(-(TREND_DAYS + 1))) > 0) return null;
  const last = dayTotals.findLastIndex((count) => count > 0);
  return last < 0 ? null : days[last];
};

export const getProjectQuietSince = (
  data: Pick<ProjectTopics, "topics" | "other">,
) =>
  getQuietSince(
    getDayTotals(data),
    getDays((data.topics[0] ?? data.other)?.series),
  );
