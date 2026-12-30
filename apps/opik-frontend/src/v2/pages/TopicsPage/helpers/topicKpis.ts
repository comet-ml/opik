import dayjs from "dayjs";
import round from "lodash/round";
import { KpiMetric, KpiMetricType } from "@/api/projects/useProjectKpiCards";
import { formatDuration } from "@/lib/date";
import { formatCost, formatExactCost } from "@/lib/money";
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

// The average, not the total: a total also rises when the topic only gets more traces.
export type TopicKpiType =
  | Exclude<KpiMetricType, "count" | "total_cost">
  | "avg_cost";

type KpiFormat = {
  format: (value: number) => string;
  // For a tooltip, when `format` hides digits. Two weeks are compared by it too, so a change below a cent still shows.
  formatExact?: (value: number) => string;
  // Errors are a percentage already, so they change in points; the others change in percent.
  unit: "pp" | "%";
  precision: number;
};

const KPI_FORMATS: Record<TopicKpiType, KpiFormat> = {
  errors: { format: formatErrorRate, unit: "pp", precision: 1 },
  avg_duration: { format: formatDuration, unit: "%", precision: 0 },
  avg_cost: {
    format: (value) => formatCost(value, { noValue: "$0" }),
    formatExact: formatExactCost,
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
  // Only when `value` hides digits.
  exactValue?: string;
  // null when there is nothing to compare with.
  change: TopicKpiChange | null;
};

const getChange = (
  current: number,
  previous: number,
  { format, formatExact = format, unit, precision }: KpiFormat,
): TopicKpiChange | null => {
  const change =
    unit === "pp"
      ? current - previous
      : calcFormatterAwarePercentage(current, previous, formatExact);
  // A rise from 0 has no percentage.
  if (change === undefined || !Number.isFinite(change)) return null;
  const value = round(change, precision);
  return { value, text: `${getSign(value)}${Math.abs(value)}${unit}` };
};

const getExactValue = (value: number, { format, formatExact }: KpiFormat) => {
  const exact = value ? formatExact?.(value) : undefined;
  return exact === format(value) ? undefined : exact;
};

const getPeriodValue = (
  stats: KpiMetric[],
  type: TopicKpiType,
  period: "current_value" | "previous_value",
): number | null => {
  const read = (metricType: KpiMetricType) =>
    stats.find((metric) => metric.type === metricType)?.[period] ?? null;
  const count = read("count");
  // The API sends 0, not null, for the error rate and the cost of a period with no traces.
  if (!count) return null;
  if (type !== "avg_cost") return read(type);
  const totalCost = read("total_cost");
  return totalCost === null ? null : totalCost / count;
};

// `canCompare` is false when the 7 days before are not a full week of topics, or have too few traces.
export const getTopicKpis = (
  stats: KpiMetric[],
  canCompare: boolean,
): Record<TopicKpiType, TopicKpi> => {
  const getKpi = (type: TopicKpiType): TopicKpi => {
    const current = getPeriodValue(stats, type, "current_value");
    if (current === null) return { value: null, change: null };
    const previous = canCompare
      ? getPeriodValue(stats, type, "previous_value")
      : null;
    const kpiFormat = KPI_FORMATS[type];
    return {
      value: kpiFormat.format(current),
      exactValue: getExactValue(current, kpiFormat),
      change:
        previous === null ? null : getChange(current, previous, kpiFormat),
    };
  };

  return {
    errors: getKpi("errors"),
    avg_duration: getKpi("avg_duration"),
    avg_cost: getKpi("avg_cost"),
  };
};
