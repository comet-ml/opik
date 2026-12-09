import { createFilter } from "@/lib/filters";
import { COLUMN_TYPE } from "@/types/shared";
import { Filters } from "@/types/filters";
import { DATE_RANGE_PRESET_PAST_30_DAYS } from "@/v2/pages-shared/traces/MetricDateRangeSelect/constants";

// The id is fixed per topic: the filters are part of the sample query's cache key, and a random id would refetch the
// sample every time a topic is selected again.
export const buildTopicFilters = (topicId: string): Filters => [
  createFilter({
    id: `topic-${topicId}`,
    field: "topic_id",
    type: COLUMN_TYPE.string,
    operator: "=",
    value: topicId,
  }),
];

// The range the logs panel opens on. "Past 30 days" starts at the UTC midnight 29 days back, the Topics window, so the
// panel's total matches a topic's count.
export const TOPICS_LOGS_DATE_RANGE = DATE_RANGE_PRESET_PAST_30_DAYS;
