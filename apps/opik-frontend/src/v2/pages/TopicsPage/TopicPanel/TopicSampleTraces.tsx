import React, { useMemo } from "react";
import { TopicStats } from "@/types/topics";
import { LOGS_SOURCE } from "@/types/traces";
import { TOPICS_STALE_TIME } from "@/constants/topics";
import useTraceSummaries from "@/api/topics/useTraceSummaries";
import useTracesList from "@/api/traces/useTracesList";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import TraceSampleRows from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRows";
import { getTraceRequestText } from "@/v2/pages-shared/traces/TraceSampleRows/helpers";
import TopicSection from "@/v2/pages/TopicsPage/TopicPanel/TopicSection";
import TopicsLogsLink from "@/v2/pages/TopicsPage/TopicsLogsLink";
import { formatTraceCount } from "@/v2/pages/TopicsPage/helpers/format";
import { buildTopicFilters } from "@/v2/pages/TopicsPage/helpers/topicFilter";

const SAMPLE_SIZE = 3;

type TopicSampleTracesProps = {
  topic: TopicStats;
  isDefault?: boolean;
  projectId: string;
  // The window's first UTC day.
  windowFrom: string;
};

const TopicSampleTraces: React.FC<TopicSampleTracesProps> = ({
  topic,
  isDefault = false,
  projectId,
  windowFrom,
}) => {
  // The same filter as the logs link, so the sample is a slice of what the link opens.
  const filters = useMemo(() => buildTopicFilters(topic.id), [topic.id]);

  // The window start bounds the trace id time, as the logs panel's range does.
  const { data, isPending, isError } = useTracesList(
    {
      projectId,
      filters,
      fromTime: `${windowFrom}T00:00:00Z`,
      page: 1,
      size: SAMPLE_SIZE,
      truncate: true,
      stripAttachments: true,
      logsSource: LOGS_SOURCE.sdk,
    },
    { staleTime: TOPICS_STALE_TIME, refetchOnWindowFocus: false },
  );

  const traceIds = useMemo(
    () =>
      (data?.content ?? [])
        .filter((trace) => !getTraceRequestText(trace))
        .map(({ id }) => id),
    [data?.content],
  );
  // isLoading, not isPending: with no ids the read is off and stays pending. A busy read is retried for a while, and
  // the rows show their ids meanwhile.
  const {
    data: summaries,
    isLoading,
    failureCount,
  } = useTraceSummaries({ projectId, traceIds });
  const isSummariesLoading = isLoading && failureCount === 0;

  return (
    <TopicSection title="Sample traces" className="py-2">
      {isError ? (
        <p className="comet-body-xs text-muted-slate">
          Couldn&apos;t load sample traces.
        </p>
      ) : (
        <TraceSampleRows
          traces={data?.content ?? []}
          projectId={projectId}
          isPending={isPending}
          pendingRows={SAMPLE_SIZE}
          summaries={summaries}
          isSummariesLoading={isSummariesLoading}
          variant="compact"
          onRowOpen={() =>
            trackEvent(OpikEvent.TOPICS_SAMPLE_TRACE_OPENED, {
              project_id: projectId,
              topic_id: topic.id,
              is_new: topic.is_new,
              is_default_topic: isDefault,
            })
          }
        />
      )}
      <TopicsLogsLink
        filters={filters}
        scopeLabel={topic.name}
        onClick={() =>
          trackEvent(OpikEvent.TOPICS_VIEW_ALL_LOGS_CLICKED, {
            project_id: projectId,
            topic_id: topic.id,
            is_new: topic.is_new,
            is_default_topic: isDefault,
            source: "topic",
          })
        }
        className="mt-1 self-start"
      >
        {topic.count === 1
          ? "View 1 log"
          : `View all ${formatTraceCount(topic.count)} logs`}
      </TopicsLogsLink>
    </TopicSection>
  );
};

export default TopicSampleTraces;
