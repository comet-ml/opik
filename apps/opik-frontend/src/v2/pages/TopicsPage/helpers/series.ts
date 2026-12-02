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

// `count` labels from the first day to the last, evenly spread.
export const pickEvenTicks = (days: string[], count: number) =>
  days.length <= count
    ? days
    : Array.from(
        { length: count },
        (_, i) => days[Math.round((i * (days.length - 1)) / (count - 1))],
      );

// The panel's chart starts at the first labelled day: earlier days are dropped, not drawn as a gap, so the line spans
// the full width. One day is drawn twice, as a flat line.
export const toChartOccurrencePoints = (
  series: TopicDayCount[],
  labelledFrom?: string,
) => {
  const points = toOccurrencePoints(series, labelledFrom).filter(
    ({ traces }) => traces !== null,
  );
  return points.length === 1 ? [points[0], points[0]] : points;
};
