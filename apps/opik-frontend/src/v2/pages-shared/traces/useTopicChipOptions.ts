import { useCallback, useMemo, useState } from "react";
import { JsonParam, useQueryParam } from "use-query-params";
import useLocalStorageState from "use-local-storage-state";
import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import useProjectTopics from "@/api/topics/useProjectTopics";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { PROJECT_TOPICS_STATUS } from "@/types/topics";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import {
  REMOVED_TOPIC_LABEL,
  TOPIC_CHIP_ID,
  buildTopicChip,
  getTopicChipEmptyMessage,
  getTopicChipOptions,
  getTopicFilterIds,
} from "@/v2/pages-shared/traces/topicChipOptions";

// Topic names change once a night.
const TOPIC_NAMES_CACHE_TIME = 60 * 60 * 1000;

type UseTopicChipOptionsParams = {
  projectId: string;
  isTracesTab: boolean;
  filtersUrlKey: string;
  filtersMemoryKey: string;
};

// The Logs topic chip. The topics read runs the 30-day counts query and shares the Topics page's rate limit,
// so Logs runs it only when a name is needed: a topic filter in the URL or the remembered filters, or the chip opened
// (`onChipOpen`). It does not retry on its own: after a failed read, opening the chip reads again.
const useTopicChipOptions = ({
  projectId,
  isTracesTab,
  filtersUrlKey,
  filtersMemoryKey,
}: UseTopicChipOptionsParams) => {
  const isTopicsEnabled = useIsFeatureEnabled(FeatureToggleKeys.TOPICS_ENABLED);
  // Off only once the toggles have loaded: until then the provider reports every toggle off.
  const { data: toggles } = useFeatureToggle({
    workspaceName: useActiveWorkspaceName(),
  });
  const isTopicsOff =
    Boolean(toggles) && toggles?.[FeatureToggleKeys.TOPICS_ENABLED] !== true;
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
  const topicIdsKey = getTopicFilterIds(sourceFilters).join(",");

  const { data, isLoading, isError, refetch } = useProjectTopics(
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
    // A ready read lists every live topic, so an id it lacks was removed by a rebuild. With Topics off, no topic
    // can be shown either.
    const isListComplete =
      isTopicsOff || data?.status === PROJECT_TOPICS_STATUS.ready;
    const options = getTopicChipOptions(
      data?.topics,
      topicIdsKey ? topicIdsKey.split(",") : [],
      isListComplete ? REMOVED_TOPIC_LABEL : undefined,
    );
    if (!isTopicsEnabled && options.length === 0) return undefined;

    return buildTopicChip(
      options,
      getTopicChipEmptyMessage({ data, isLoading, isError }),
    );
  }, [data, topicIdsKey, isTopicsEnabled, isTopicsOff, isLoading, isError]);

  const onChipOpen = useCallback(
    (chipId: string | null) => {
      if (chipId !== TOPIC_CHIP_ID) return;
      setRequestedFor(projectId);
      if (isError) refetch();
    },
    [projectId, isError, refetch],
  );

  return { topicChip, onChipOpen };
};

export default useTopicChipOptions;
