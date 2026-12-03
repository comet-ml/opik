import React from "react";
import { Link } from "@tanstack/react-router";
import { ArrowUpRight } from "lucide-react";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { NO_TOPIC_ID } from "@/constants/topics";
import { useActiveProjectId, useActiveWorkspaceName } from "@/store/AppStore";
import {
  formatShareChip,
  formatTraces,
} from "@/v2/pages/TopicsPage/helpers/format";
import {
  buildTopicFilters,
  buildTopicLogsSearch,
} from "@/v2/pages/TopicsPage/helpers/topicFilter";

const NO_TOPIC_SEARCH = buildTopicLogsSearch(buildTopicFilters(NO_TOPIC_ID));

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
  const workspaceName = useActiveWorkspaceName();

  if (!projectId || count <= 0 || totalTraces <= 0) return null;

  const isSingle = count === 1;
  const share = formatShareChip(count / totalTraces);
  const topicsText =
    topicCount === 1 ? "the topic" : `any of the ${topicCount} topics`;

  return (
    <div className="flex h-7 items-center justify-between gap-2 rounded border border-dashed border-border bg-soft-background px-2">
      <p className="comet-body-xs min-w-0 truncate text-muted-slate">
        <span>{isSingle ? "There is " : "There are "}</span>
        <span className="text-foreground">
          {`${formatTraces(count)} (${share} share)`}
        </span>
        <span>{` that ${isSingle ? "doesn’t" : "don’t"} fit ${topicsText}.`}</span>
      </p>
      <Link
        to="/$workspaceName/projects/$projectId/logs"
        params={{ workspaceName, projectId }}
        search={NO_TOPIC_SEARCH}
        onClick={() =>
          trackEvent(OpikEvent.TOPICS_VIEW_ALL_LOGS_CLICKED, {
            project_id: projectId,
            topic_id: NO_TOPIC_ID,
          })
        }
        className="comet-body-xs flex h-4 shrink-0 items-center gap-0.5 rounded-sm text-foreground outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring"
      >
        <span>View logs</span>
        <ArrowUpRight className="size-3" />
      </Link>
    </div>
  );
};

export default NoTopicRow;
