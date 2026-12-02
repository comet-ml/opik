import { createFilter } from "@/lib/filters";
import { COLUMN_TYPE } from "@/types/shared";
import { Filters } from "@/types/filters";
import { LOGS_TYPE } from "@/constants/traces";
import {
  DATE_RANGE_PRESET_PAST_30_DAYS,
  DEFAULT_DATE_URL_KEY,
} from "@/v2/pages-shared/traces/MetricDateRangeSelect/constants";

export const buildTopicFilters = (topicId: string): Filters => [
  createFilter({
    field: "topic_id",
    type: COLUMN_TYPE.string,
    operator: "=",
    value: topicId,
  }),
];

// The Logs search for a topic's traces. Logs keeps the user's last range; "Past 30 days" starts at the UTC midnight 29
// days back, the Topics window.
export const buildTopicLogsSearch = (filters?: Filters) => ({
  logsType: LOGS_TYPE.traces,
  ...(filters && { traces_filters: filters }),
  [DEFAULT_DATE_URL_KEY]: DATE_RANGE_PRESET_PAST_30_DAYS,
});
