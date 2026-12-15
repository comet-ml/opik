import isArray from "lodash/isArray";
import isObject from "lodash/isObject";
import sortBy from "lodash/sortBy";
import uniq from "lodash/uniq";
import { COLUMN_TYPE } from "@/types/shared";
import { Filter } from "@/types/filters";
import {
  PROJECT_TOPICS_STATUS,
  ProjectTopics,
  TopicStats,
} from "@/types/topics";
import { NO_TOPIC_ID, NO_TOPIC_LABEL } from "@/constants/topics";
import {
  ChipDefinition,
  SingleSelectChipDefinition,
} from "@/shared/filter-chips/types";

export const TOPIC_CHIP_ID = "topic_id";

export type TopicChipOptions = SingleSelectChipDefinition["options"];

export const REMOVED_TOPIC_LABEL = "Removed topic";

// Takes the raw URL or remembered value: it can hold anything, null entries included.
export const getTopicFilterIds = (filters: unknown) => {
  if (!isArray(filters)) return [];
  return uniq(
    filters
      .filter(
        (filter): filter is Filter =>
          isObject(filter) &&
          (filter as Filter).field === TOPIC_CHIP_ID &&
          Boolean((filter as Filter).value),
      )
      .map(({ value }) => String(value)),
  );
};

// Logs drops a filter value that is not an option, so each topic id the list lacks is added. Its label is
// `missingLabel` when the caller knows the topic is gone, else the id itself.
export const getTopicChipOptions = (
  topics: Pick<TopicStats, "id" | "name" | "rank">[] = [],
  topicIds: string[] = [],
  missingLabel?: string,
): TopicChipOptions => {
  const options: TopicChipOptions =
    topics.length === 0
      ? []
      : [
          ...sortBy(topics, "rank").map(({ id, name }) => ({
            label: name,
            value: id,
          })),
          { label: NO_TOPIC_LABEL, value: NO_TOPIC_ID },
        ];
  const listed = new Set(options.map(({ value }) => value));
  return [
    ...options,
    ...topicIds
      .filter((id) => !listed.has(id))
      .map((id) => ({
        label: id === NO_TOPIC_ID ? NO_TOPIC_LABEL : (missingLabel ?? id),
        value: id,
      })),
  ];
};

// The chip's text when it has no options. Undefined before the topics are requested.
export const getTopicChipEmptyMessage = ({
  data,
  isLoading,
  isError,
}: {
  data?: ProjectTopics;
  isLoading: boolean;
  isError: boolean;
}) => {
  if (isLoading) return "Loading topics…";
  if (isError) return "Couldn't load topics";
  if (!data) return undefined;
  if (data.status === PROJECT_TOPICS_STATUS.too_large) {
    return "Too many traces to list topics";
  }
  return "No topics yet";
};

export const buildTopicChip = (
  options: TopicChipOptions,
  emptyMessage?: string,
): ChipDefinition => ({
  id: TOPIC_CHIP_ID,
  field: TOPIC_CHIP_ID,
  label: "Topic",
  kind: "single-select",
  options,
  emptyMessage,
  columnType: COLUMN_TYPE.string,
  operator: "=",
});
