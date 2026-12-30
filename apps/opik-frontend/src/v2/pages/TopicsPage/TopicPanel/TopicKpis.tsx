import React from "react";
import { TopicStats } from "@/types/topics";
import { LOGS_SOURCE } from "@/types/traces";
import { TOPICS_STALE_TIME } from "@/constants/topics";
import useProjectKpiCards from "@/api/projects/useProjectKpiCards";
import { cn } from "@/lib/utils";
import {
  getTrendConfig,
  TREND_COLOR_CLASS,
} from "@/shared/PercentageTrend/PercentageTrend";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { Button } from "@/ui/button";
import { Skeleton } from "@/ui/skeleton";
import TopicSection from "@/v2/pages/TopicsPage/TopicPanel/TopicSection";
import {
  getLastWeekInterval,
  getTopicKpis,
  TopicKpiChange,
  TopicKpiType,
} from "@/v2/pages/TopicsPage/helpers/topicKpis";
import { buildTopicFilters } from "@/v2/pages/TopicsPage/helpers/topicFilter";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

type KpiColumn = {
  type: TopicKpiType;
  title: string;
};

// "Technical": a trace with error_info, not a person who did not get help.
const KPI_COLUMNS: KpiColumn[] = [
  { type: "errors", title: "Technical errors" },
  { type: "avg_duration", title: "Avg duration" },
  { type: "avg_cost", title: "Avg cost" },
];

// A rise is worse for all three numbers.
const KpiChange: React.FC<{ change: TopicKpiChange }> = ({ change }) => {
  const { Icon, variant } = getTrendConfig(change.value, "inverted", 1);
  return (
    <span className="comet-body-xs flex items-center gap-0.5 text-muted-slate">
      <Icon className={cn("size-3 shrink-0", TREND_COLOR_CLASS[variant])} />
      <span>{change.text}</span>
    </span>
  );
};

type TopicKpisProps = {
  topic: TopicStats;
  trend?: TopicTrend;
  projectId: string;
};

// The open topic's technical errors, time and cost over the last 7 full days, against the 7 before.
const TopicKpis: React.FC<TopicKpisProps> = ({ topic, trend, projectId }) => {
  // The same filter and source as the sample traces and the logs link. The series ends today, so the window is the
  // Weekly change's.
  const { data, isError, refetch } = useProjectKpiCards(
    {
      projectId,
      entityType: "traces",
      filters: buildTopicFilters(topic.id),
      ...getLastWeekInterval(topic.series.at(-1)!.day),
      logsSource: LOGS_SOURCE.sdk,
    },
    { staleTime: TOPICS_STALE_TIME, refetchOnWindowFocus: false },
  );
  // The Weekly change card already says why two weeks cannot be compared.
  const kpis = data && getTopicKpis(data.stats, trend?.noChange === null);

  return (
    <TopicSection
      title="Last 7 full days vs the 7 days before"
      className="py-2"
    >
      {isError && !kpis ? (
        <div className="flex items-center gap-1">
          <p className="comet-body-xs text-muted-slate">
            Couldn&apos;t load technical errors, duration and cost.
          </p>
          <Button variant="link" size="3xs" onClick={() => refetch()}>
            Try again
          </Button>
        </div>
      ) : (
        <dl className="grid grid-cols-3 gap-2" aria-busy={!kpis}>
          {KPI_COLUMNS.map(({ type, title }) => (
            <div key={type} className="flex min-w-0 flex-col gap-0.5">
              <dt className="comet-body-xs text-muted-slate">{title}</dt>
              <dd className="flex min-w-0 flex-wrap items-center gap-x-1.5">
                {kpis ? (
                  <>
                    <TooltipWrapper content={kpis[type].exactValue}>
                      <span
                        // The keyboard and a screen reader get the exact value too.
                        tabIndex={kpis[type].exactValue ? 0 : undefined}
                        aria-description={kpis[type].exactValue}
                        className="comet-body-s text-foreground"
                      >
                        {kpis[type].value ?? "N/A"}
                      </span>
                    </TooltipWrapper>
                    {kpis[type].change && (
                      <KpiChange change={kpis[type].change} />
                    )}
                  </>
                ) : (
                  <Skeleton className="h-5 w-16" />
                )}
              </dd>
            </div>
          ))}
        </dl>
      )}
    </TopicSection>
  );
};

export default TopicKpis;
