import { CHART_TYPE } from "@/constants/chart";
import { METRIC_NAME_TYPE } from "@/api/projects/useProjectMetric";
import { ProjectMetricsWidget } from "@/types/dashboard";

const DEFAULT_TITLE = "Project metrics";

export const METRIC_LABELS: Record<string, string> = {
  [METRIC_NAME_TYPE.FEEDBACK_SCORES]: "Trace metrics",
  [METRIC_NAME_TYPE.TRACE_COUNT]: "Number of traces",
  [METRIC_NAME_TYPE.TRACE_DURATION]: "Trace duration",
  [METRIC_NAME_TYPE.TOKEN_USAGE]: "Token usage",
  [METRIC_NAME_TYPE.COST]: "Estimated cost",
  [METRIC_NAME_TYPE.FAILED_GUARDRAILS]: "Failed guardrails",
  [METRIC_NAME_TYPE.THREAD_COUNT]: "Number of threads",
  [METRIC_NAME_TYPE.THREAD_DURATION]: "Thread duration",
  [METRIC_NAME_TYPE.THREAD_COST]: "Thread estimated cost",
  [METRIC_NAME_TYPE.THREAD_FEEDBACK_SCORES]: "Thread metrics",
  [METRIC_NAME_TYPE.SPAN_COUNT]: "Number of spans",
  [METRIC_NAME_TYPE.SPAN_DURATION]: "Span duration",
  [METRIC_NAME_TYPE.SPAN_COST]: "Span estimated cost",
  [METRIC_NAME_TYPE.SPAN_FEEDBACK_SCORES]: "Span metrics",
  [METRIC_NAME_TYPE.SPAN_TOKEN_USAGE]: "Span token usage",
};

const FEEDBACK_SCORE_METRIC_TYPES = [
  METRIC_NAME_TYPE.FEEDBACK_SCORES,
  METRIC_NAME_TYPE.THREAD_FEEDBACK_SCORES,
  METRIC_NAME_TYPE.SPAN_FEEDBACK_SCORES,
];

const DURATION_METRIC_TYPES = [
  METRIC_NAME_TYPE.TRACE_DURATION,
  METRIC_NAME_TYPE.THREAD_DURATION,
  METRIC_NAME_TYPE.SPAN_DURATION,
];

const DURATION_LABELS: Record<string, string> = {
  p50: "P50",
  p90: "P90",
  p99: "P99",
};

const TOKEN_USAGE_METRIC_TYPES = [
  METRIC_NAME_TYPE.TOKEN_USAGE,
  METRIC_NAME_TYPE.SPAN_TOKEN_USAGE,
];

const calculateProjectMetricsTitle = (
  config: Record<string, unknown>,
): string => {
  const widgetConfig = config as ProjectMetricsWidget["config"];
  const metricType = widgetConfig.metricType;

  if (!metricType) {
    return DEFAULT_TITLE;
  }

  const baseTitle = METRIC_LABELS[metricType] || DEFAULT_TITLE;

  // For feedback score metrics with exactly one score selected
  if (
    FEEDBACK_SCORE_METRIC_TYPES.includes(metricType as METRIC_NAME_TYPE) &&
    widgetConfig.feedbackScores?.length === 1
  ) {
    return `${baseTitle} - ${widgetConfig.feedbackScores[0]}`;
  }

  // For duration metrics with exactly one percentile selected
  if (
    DURATION_METRIC_TYPES.includes(metricType as METRIC_NAME_TYPE) &&
    widgetConfig.durationMetrics?.length === 1
  ) {
    const percentile = widgetConfig.durationMetrics[0];
    const percentileLabel =
      DURATION_LABELS[percentile] || percentile.toUpperCase();
    return `${baseTitle} - ${percentileLabel}`;
  }

  // For token usage metrics with exactly one usage key selected
  if (
    TOKEN_USAGE_METRIC_TYPES.includes(metricType as METRIC_NAME_TYPE) &&
    widgetConfig.usageMetrics?.length === 1
  ) {
    const usageKey = widgetConfig.usageMetrics[0];
    return `${baseTitle} - ${usageKey}`;
  }

  return baseTitle;
};

export const isCostMetricType = (
  metricName: METRIC_NAME_TYPE | undefined,
): boolean =>
  metricName === METRIC_NAME_TYPE.COST ||
  metricName === METRIC_NAME_TYPE.THREAD_COST ||
  metricName === METRIC_NAME_TYPE.SPAN_COST;

export const isFeedbackScoreMetricType = (
  metricName: METRIC_NAME_TYPE,
): boolean => FEEDBACK_SCORE_METRIC_TYPES.includes(metricName);

export const widgetHelpers = {
  getDefaultConfig: () => ({
    chartType: CHART_TYPE.line,
    metricType: METRIC_NAME_TYPE.TRACE_COUNT,
  }),
  calculateTitle: calculateProjectMetricsTitle,
};
