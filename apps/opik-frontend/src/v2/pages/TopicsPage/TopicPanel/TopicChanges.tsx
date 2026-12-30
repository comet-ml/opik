import React from "react";
import { ChartPie, TrendingUpDown } from "lucide-react";
import { TopicStats } from "@/types/topics";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { SHARE_HINT } from "@/v2/pages/TopicsPage/constants";
import {
  formatPoints,
  formatShareChip,
  formatTraces,
  NO_CHANGE_TEXT,
} from "@/v2/pages/TopicsPage/helpers/format";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";
import TopicStatCard from "@/v2/pages/TopicsPage/TopicPanel/TopicStatCard";

const VALUE_CLASS = "comet-body-s text-foreground";
const NOTE_CLASS = "pt-[3px] text-[9px] leading-[13px] text-muted-slate";

type TopicChangesProps = {
  topic: TopicStats;
  trend?: TopicTrend;
};

// Traffic over the 30 days, and the weekly change of the share in points: the last 7 full days against the 7 before.
// With no change to show, the card says why.
const TopicChanges: React.FC<TopicChangesProps> = ({ topic, trend }) => (
  <dl className="grid grid-cols-2 gap-2">
    <TopicStatCard icon={ChartPie} title="Traffic">
      <TooltipWrapper content={SHARE_HINT}>
        <span
          tabIndex={0}
          aria-description={SHARE_HINT}
          className={VALUE_CLASS}
        >{`${formatShareChip(topic.share)} share`}</span>
      </TooltipWrapper>
      <span className={NOTE_CLASS}>{formatTraces(topic.count)}</span>
    </TopicStatCard>
    <TopicStatCard icon={TrendingUpDown} title="Weekly change">
      {trend && trend.sharePoints !== null ? (
        <>
          <span className={VALUE_CLASS}>{formatPoints(trend.sharePoints)}</span>
          <span className={NOTE_CLASS}>vs prior 7 days</span>
        </>
      ) : (
        <>
          <span className={VALUE_CLASS}>–</span>
          <span className={`${NOTE_CLASS} basis-full`}>
            {trend?.noChange && NO_CHANGE_TEXT[trend.noChange]}
          </span>
        </>
      )}
    </TopicStatCard>
  </dl>
);

export default TopicChanges;
