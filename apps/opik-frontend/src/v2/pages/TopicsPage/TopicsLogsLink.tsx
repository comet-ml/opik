import React from "react";
import { Filters } from "@/types/filters";
import { LOGS_SOURCE, TRACE_VISIBILITY_MODE } from "@/types/traces";
import { useActiveProjectId } from "@/store/AppStore";
import { cn } from "@/lib/utils";
import TraceLogsSidebar from "@/v2/pages-shared/traces/TraceLogsSidebar/TraceLogsSidebar";
import TraceLogsSidebarButton from "@/v2/pages-shared/traces/TraceLogsSidebar/TraceLogsSidebarButton";
import { useTraceLogsSidebarControls } from "@/v2/pages-shared/traces/TraceLogsSidebar/useTraceLogsSidebarControls";
import {
  DEFAULT_TRACE_LOGS_VIEW_CONFIG,
  TraceLogsViewConfig,
} from "@/v2/pages-shared/traces/TraceLogsView/TraceLogsView";
import { TOPICS_LOGS_DATE_RANGE } from "@/v2/pages/TopicsPage/helpers/topicFilter";

// The traces Logs shows, so the panel's total matches a topic's count.
const TOPICS_LOGS_VIEW_CONFIG: TraceLogsViewConfig = {
  ...DEFAULT_TRACE_LOGS_VIEW_CONFIG,
  storageNamespace: "topics-",
  visibilityMode: TRACE_VISIBILITY_MODE.default,
  defaultDateRangePreset: TOPICS_LOGS_DATE_RANGE,
};

// One panel for the page: the topic panel and the Other row can both be on screen, and each link writes the shared
// tls_* params this instance reads.
export const TopicsLogsSidebar: React.FC<{ projectId: string }> = ({
  projectId,
}) => {
  const { open, closeSidebar } = useTraceLogsSidebarControls();

  return (
    <TraceLogsSidebar
      open={open}
      onClose={closeSidebar}
      projectId={projectId}
      logsSource={LOGS_SOURCE.sdk}
      title="Logs"
      viewConfig={TOPICS_LOGS_VIEW_CONFIG}
      scopeTooltip="These traces are locked to this topic. Add filters to narrow them down."
    />
  );
};

type TopicsLogsLinkProps = {
  // Without filters the panel opens all the project's traces in the window.
  filters?: Filters;
  // Names the locked filters in the panel.
  scopeLabel?: string;
  onClick?: () => void;
  className?: string;
  children: string;
};

// Opens TopicsLogsSidebar. The filters are a locked scope: users can add filters on top but cannot remove them.
const TopicsLogsLink: React.FC<TopicsLogsLinkProps> = ({
  filters,
  scopeLabel,
  onClick,
  className,
  children,
}) => {
  const projectId = useActiveProjectId() ?? "";

  return (
    <TraceLogsSidebarButton
      projectId={projectId}
      sourceFilters={filters}
      lockScope={Boolean(filters)}
      scopeLabel={scopeLabel}
      dateRange={TOPICS_LOGS_DATE_RANGE}
      label={children}
      variant="link"
      renderSidebar={false}
      onOpen={onClick}
      className={cn(
        "comet-body-xs h-6 rounded-sm px-0 text-foreground no-underline outline-none hover:text-foreground hover:underline focus-visible:ring-2 focus-visible:ring-ring active:text-foreground dark:hover:text-foreground [&>svg]:ml-0.5 [&>svg]:size-3",
        className,
      )}
    />
  );
};

export default TopicsLogsLink;
