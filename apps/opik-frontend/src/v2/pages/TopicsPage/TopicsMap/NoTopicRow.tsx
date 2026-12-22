import React from "react";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { NO_TOPIC_ID } from "@/constants/topics";
import { useActiveProjectId } from "@/store/AppStore";
import {
  formatShareChip,
  formatTraces,
} from "@/v2/pages/TopicsPage/helpers/format";
import { buildTopicFilters } from "@/v2/pages/TopicsPage/helpers/topicFilter";
import TopicsLogsLink from "@/v2/pages/TopicsPage/TopicsLogsLink";

const NO_TOPIC_FILTERS = buildTopicFilters(NO_TOPIC_ID);

type NoTopicRowProps = {
  count: number;
  totalTraces: number;
  topicCount: number;
};

const NoTopicRow: React.FC<NoTopicRowProps> = ({
  count,
  totalTraces,
  topicCount,
}) => {
  const projectId = useActiveProjectId();

  if (!projectId || count <= 0 || totalTraces <= 0) return null;

  const isSingle = count === 1;
  const share = formatShareChip(count / totalTraces);
  const topicsText =
    topicCount === 1 ? "the topic" : `any of the ${topicCount} topics`;

  return (
    <div className="flex min-h-7 items-center justify-between gap-2 rounded border border-dashed border-border bg-soft-background px-2">
      <p className="comet-body-xs min-w-0 truncate text-muted-slate">
        <span>{isSingle ? "There is " : "There are "}</span>
        <span className="text-foreground">
          {`${formatTraces(count)} (${share} share)`}
        </span>
        <span>{` that ${isSingle ? "doesn’t" : "don’t"} fit ${topicsText}.`}</span>
      </p>
      <TopicsLogsLink
        filters={NO_TOPIC_FILTERS}
        scopeLabel="Other"
        onClick={() =>
          trackEvent(OpikEvent.TOPICS_VIEW_ALL_LOGS_CLICKED, {
            project_id: projectId,
            topic_id: NO_TOPIC_ID,
            source: "other",
          })
        }
        className="shrink-0"
      >
        View logs
      </TopicsLogsLink>
    </div>
  );
};

export default NoTopicRow;
