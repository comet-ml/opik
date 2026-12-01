import { TopicDayCount } from "@/types/topics";

// Days before labelled_from come back as 0 because nothing was labelled yet: a gap, not a zero.
export const toSeriesValues = (
  series: TopicDayCount[],
  labelledFrom?: string,
): (number | null)[] =>
  series.map(({ day, count }) =>
    labelledFrom && day < labelledFrom ? null : count,
  );

// Full days only: today, the series' last day, is still filling in.
export const toOccurrencePoints = (
  series: TopicDayCount[],
  labelledFrom?: string,
) => {
  const days = series.slice(0, -1);
  const values = toSeriesValues(days, labelledFrom);
  return days.map(({ day }, i) => ({ day, traces: values[i] }));
};
