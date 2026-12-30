import dayjs from "dayjs";
import isNil from "lodash/isNil";
import round from "lodash/round";
import { KpiMetric, KpiMetricType } from "@/api/projects/useProjectKpiCards";
import { formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import { calcFormatterAwarePercentage } from "@/lib/percentage";

const WEEK_DAYS = 7;

const getDayBefore = (day: string, days: number) =>
  dayjs(day).subtract(days, "day").format("YYYY-MM-DD");

// The last 7 full UTC days. The backend compares them with the period of the same length before them.
export const getLastWeekInterval = (today: string) => ({
  intervalStart: `${getDayBefore(today, WEEK_DAYS)}T00:00:00.000Z`,
  intervalEnd: `${getDayBefore(today, 1)}T23:59:59.999Z`,
});

const MIN_SHOWN_PERCENT = 0.1;
const MAX_PARTIAL_PERCENT = 99.9;

export const formatErrorRate = (percent: number) => {
  if (percent > 0 && percent < MIN_SHOWN_PERCENT) {
    return `<${MIN_SHOWN_PERCENT}%`;
  }
  // 99.96% is not every trace, so it does not round up to 100%.
  return percent < 100
    ? `${Math.min(round(percent, 1), MAX_PARTIAL_PERCENT)}%`
    : "100%";
};

export type TopicKpiType = Exclude<KpiMetricType, "count">;

type KpiFormat = {
  format: (value: number) => string;
  // Errors are a percentage already, so they change in points; the others change in percent.
  unit: "pp" | "%";
  precision: number;
};

const KPI_FORMATS: Record<TopicKpiType, KpiFormat> = {
  errors: { format: formatErrorRate, unit: "pp", precision: 1 },
  avg_duration: { format: formatDuration, unit: "%", precision: 0 },
  total_cost: {
    format: (value) => formatCost(value, { noValue: "$0" }),
    unit: "%",
    precision: 0,
  },
};

const getSign = (value: number) => {
  if (value > 0) return "+";
  if (value < 0) return "−";
  return "±";
};

export type TopicKpiChange = {
  // Rounded as shown: 0 is no change.
  value: number;
  text: string;
};

export type TopicKpi = {
  // null when the topic has no traces in the last 7 days, or none with this value.
  value: string | null;
  // null when there is nothing to compare with.
  change: TopicKpiChange | null;
};

const getChange = (
  current: number,
  previous: number,
  { format, unit, precision }: KpiFormat,
): TopicKpiChange | null => {
  const change =
    unit === "pp"
      ? current - previous
      : calcFormatterAwarePercentage(current, previous, format);
  // A rise from 0 has no percentage.
  if (change === undefined || !Number.isFinite(change)) return null;
  const value = round(change, precision);
  return { value, text: `${getSign(value)}${Math.abs(value)}${unit}` };
};

// `canCompare` is false when the 7 days before are not a full week of topics, or have too few traces.
export const getTopicKpis = (
  stats: KpiMetric[],
  canCompare: boolean,
): Record<TopicKpiType, TopicKpi> => {
  const find = (type: KpiMetricType) =>
    stats.find((metric) => metric.type === type);
  const count = find("count");
  // The API sends 0, not null, for the error rate and the cost of a period with no traces.
  const hasTraces = Boolean(count?.current_value);
  const hasTracesBefore = Boolean(count?.previous_value);

  const getKpi = (type: TopicKpiType): TopicKpi => {
    const metric = find(type);
    const current = metric?.current_value;
    const previous = metric?.previous_value;
    if (!hasTraces || isNil(current)) return { value: null, change: null };
    return {
      value: KPI_FORMATS[type].format(current),
      change:
        canCompare && hasTracesBefore && !isNil(previous)
          ? getChange(current, previous, KPI_FORMATS[type])
          : null,
    };
  };

  return {
    errors: getKpi("errors"),
    avg_duration: getKpi("avg_duration"),
    total_cost: getKpi("total_cost"),
  };
};
