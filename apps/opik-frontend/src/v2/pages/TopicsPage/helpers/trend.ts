import compact from "lodash/compact";
import sum from "lodash/sum";
import { ProjectTopics, TopicDayCount } from "@/types/topics";

// The weekly change compares the last 7 full UTC days with the 7 days before them. The series is oldest first with
// today last (the read API's contract), so both weeks are positions from its end. Today is still filling in, so it is
// in neither.
const TREND_DAYS = 7;
// Both weeks and today.
const WINDOW_DAYS = 2 * TREND_DAYS + 1;
// Under this many traces in the two weeks together, a change in points says little.
const MIN_TRACES_TO_COMPARE = 20;

const lastWeek = <T>(items: T[]) => items.slice(-(TREND_DAYS + 1), -1);
const weekBefore = <T>(items: T[]) =>
  items.slice(-WINDOW_DAYS, -(TREND_DAYS + 1));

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
): number[] => {
  const totals: number[] = [];
  for (const { series } of compact([...data.topics, data.other])) {
    series.forEach(({ count }, i) => {
      totals[i] = (totals[i] ?? 0) + count;
    });
  }
  return totals;
};

type ProjectTrendWindowParams = {
  days: string[];
  dayTotals: number[];
  // The first day with a labelled trace; earlier days are 0 because nothing was labelled yet.
  labelledFrom?: string;
};

const getProjectNoChange = ({
  beforeFrom,
  labelledFrom,
  total,
  totalBefore,
}: Omit<ProjectTrendWindow, "noChange"> & {
  labelledFrom?: string;
}): NO_CHANGE_REASON | null => {
  if (beforeFrom === null || totalBefore === 0) {
    return NO_CHANGE_REASON.tooYoung;
  }
  // Labelling started inside the earlier week, so it is not a full week.
  if (labelledFrom && labelledFrom > beforeFrom) {
    return NO_CHANGE_REASON.tooYoung;
  }
  if (total === 0) return NO_CHANGE_REASON.noRecentTraces;
  return null;
};

export const getProjectTrendWindow = ({
  days,
  dayTotals,
  labelledFrom,
}: ProjectTrendWindowParams): ProjectTrendWindow => {
  // The read API may send a shorter window: with fewer than WINDOW_DAYS days there is no earlier week.
  const beforeFrom = days.length >= WINDOW_DAYS ? days.at(-WINDOW_DAYS)! : null;
  const total = sum(lastWeek(dayTotals));
  const totalBefore = sum(weekBefore(dayTotals));
  const noChange = getProjectNoChange({
    beforeFrom,
    labelledFrom,
    total,
    totalBefore,
  });
  return { beforeFrom, total, totalBefore, noChange };
};

const withoutChange = (reason: NO_CHANGE_REASON): TopicTrend => ({
  sharePoints: null,
  noChange: reason,
});

type TopicTrendParams = {
  series: TopicDayCount[];
  // Born after the project's first build, in the last 7 days (the read API's is_new).
  isNew?: boolean;
};

// Not gated on the topic's born date: every run labels the whole window again, so a topic's series covers every
// labelled day, whenever the topic was made. The project's window (labelled_from) is the only age gate.
export const getTopicTrend = (
  { series, isNew = false }: TopicTrendParams,
  window: ProjectTrendWindow,
): TopicTrend => {
  if (window.noChange) return withoutChange(window.noChange);
  if (isNew) return withoutChange(NO_CHANGE_REASON.newTopic);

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
      { series: topic.series, isNew: topic.is_new },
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
