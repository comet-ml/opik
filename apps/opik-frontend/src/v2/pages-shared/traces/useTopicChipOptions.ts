import { useCallback, useMemo, useState } from "react";
import isArray from "lodash/isArray";
import { JsonParam, useQueryParam } from "use-query-params";
import useLocalStorageState from "use-local-storage-state";
import useProjectTopics from "@/api/topics/useProjectTopics";
import { Filter } from "@/types/filters";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { PROJECT_TOPICS_STATUS, ProjectTopics } from "@/types/topics";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import {
  TOPIC_CHIP_ID,
  buildTopicChip,
  getTopicChipOptions,
  getTopicFilterIds,
} from "@/v2/pages-shared/traces/topicChipOptions";

// Topic names change once a night.
const TOPIC_NAMES_CACHE_TIME = 60 * 60 * 1000;

// The chip's text when it has no options. Undefined before the topics are requested.
const getEmptyMessage = ({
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

type UseTopicChipOptionsParams = {
  projectId: string;
  isTracesTab: boolean;
  filtersUrlKey: string;
  filtersMemoryKey: string;
};

// The Logs topic chip. The topics read runs the 30-day counts query and shares the Topics page's rate limit,
// so Logs runs it only when a name is needed: a topic filter in the URL or the remembered filters, or the chip opened
// (`onChipOpen`). It does not retry: a failed read leaves the chip with the topic ids.
const useTopicChipOptions = ({
  projectId,
  isTracesTab,
  filtersUrlKey,
  filtersMemoryKey,
}: UseTopicChipOptionsParams) => {
  const isTopicsEnabled = useIsFeatureEnabled(FeatureToggleKeys.TOPICS_ENABLED);
  // Per project: the tab stays mounted when the project changes.
  const [requestedFor, setRequestedFor] = useState<string>();

  // Raw, before the chips sanitize them: a topic filter must keep its chip before the toggles and the topics load.
  const [urlFilters] = useQueryParam<unknown>(filtersUrlKey, JsonParam);
  // Logs restores the remembered filters when the URL has none, as useFilterChips does.
  const [rememberedFilters] = useLocalStorageState<unknown>(filtersMemoryKey, {
    storageSync: false,
  });
  const sourceFilters = urlFilters ?? rememberedFilters;
  // A string, so the memo below survives filter edits that keep the same topic ids.
  const topicIdsKey = getTopicFilterIds(
    isArray(sourceFilters) ? (sourceFilters as Filter[]) : [],
  ).join(",");

  const { data, isLoading, isError } = useProjectTopics(
    { projectId },
    {
      enabled:
        isTopicsEnabled &&
        isTracesTab &&
        (requestedFor === projectId || topicIdsKey !== ""),
      retry: false,
      staleTime: TOPIC_NAMES_CACHE_TIME,
      gcTime: TOPIC_NAMES_CACHE_TIME,
    },
  );

  const topicChip = useMemo(() => {
    const options = getTopicChipOptions(
      data?.topics,
      topicIdsKey ? topicIdsKey.split(",") : [],
    );
    if (!isTopicsEnabled && options.length === 0) return undefined;

    return buildTopicChip(
      options,
      getEmptyMessage({ data, isLoading, isError }),
    );
  }, [data, topicIdsKey, isTopicsEnabled, isLoading, isError]);

  const onChipOpen = useCallback(
    (chipId: string | null) => {
      if (chipId === TOPIC_CHIP_ID) setRequestedFor(projectId);
    },
    [projectId],
  );

  return { topicChip, onChipOpen };
};

export default useTopicChipOptions;
