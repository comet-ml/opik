import React from "react";
import { ChartPie, Clock, ListTree } from "lucide-react";
import { TopicStats } from "@/types/topics";
import NewTag from "@/v2/pages/TopicsPage/Topic/NewTag";
import RankBadge from "@/v2/pages/TopicsPage/Topic/RankBadge";
import TopicMetric from "@/v2/pages/TopicsPage/TopicsMap/TopicMetric";
import TopicSparkline from "@/v2/pages/TopicsPage/TopicsMap/TopicSparkline";
import { CHANGE_TITLE, TODAY_SO_FAR } from "@/v2/pages/TopicsPage/constants";
import {
  formatShareChange,
  formatShareChip,
  formatTopicDate,
  formatTraces,
} from "@/v2/pages/TopicsPage/helpers/format";
import { toOccurrencePoints } from "@/v2/pages/TopicsPage/helpers/series";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

type TopicHoverCardProps = {
  topic: TopicStats;
  position: number;
  trend?: TopicTrend;
  labelledFrom?: string;
};

const TopicHoverCard: React.FC<TopicHoverCardProps> = ({
  topic,
  position,
  trend,
  labelledFrom,
}) => {
  const points = toOccurrencePoints(topic.series, labelledFrom);
  const values = points.map(({ traces }) => traces);
  const hasLine = values.some((value) => value !== null);
  const isTodayOnly = points.some(({ isToday }) => isToday);
  const change = formatShareChange(trend);

  return (
    <div className="flex flex-col">
      <div className="flex items-start gap-1 px-2 pt-1">
        <span className="pt-[3px]">
          <RankBadge rank={position} small />
        </span>
        <span className="comet-body-xs-accented min-w-0 break-words py-0.5 text-foreground-secondary">
          {topic.name}
        </span>
        {topic.is_new && (
          <span className="pt-0.5">
            <NewTag />
          </span>
        )}
      </div>
      <div className="p-1">
        <div className="h-px bg-border" />
      </div>
      <div className="flex flex-col gap-2 px-2 pb-2 pt-1.5">
        <div className="flex flex-wrap gap-x-1.5 gap-y-0.5 py-0.5">
          <TopicMetric icon={ChartPie}>
            <span>{`${formatShareChip(topic.share)} share`}</span>
            {change && (
              <span
                title={trend?.sharePoints != null ? CHANGE_TITLE : undefined}
              >{` (${change})`}</span>
            )}
          </TopicMetric>
          <TopicMetric icon={ListTree}>{formatTraces(topic.count)}</TopicMetric>
          <TopicMetric icon={Clock}>
            {`Topic created ${formatTopicDate(topic.born)}`}
          </TopicMetric>
        </div>
        {hasLine && (
          <div className="flex flex-col gap-0.5">
            <TopicSparkline values={values} />
            {isTodayOnly && (
              <span className="comet-body-xs text-muted-slate">
                {TODAY_SO_FAR}
              </span>
            )}
          </div>
        )}
        <p className="comet-body-xs line-clamp-3 text-foreground">
          {topic.definition}
        </p>
      </div>
    </div>
  );
};

export default TopicHoverCard;
