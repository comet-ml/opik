import React from "react";
import { TopicStats } from "@/types/topics";
import NewTag from "@/v2/pages/TopicsPage/Topic/NewTag";
import RankBadge from "@/v2/pages/TopicsPage/Topic/RankBadge";

type TopicPanelHeaderProps = {
  topic: TopicStats;
  position: number;
};

const TopicPanelHeader: React.FC<TopicPanelHeaderProps> = ({
  topic,
  position,
}) => (
  <div className="flex h-10 shrink-0 items-center justify-between gap-2 border-b border-border px-3">
    <div className="flex min-w-0 items-center gap-2">
      <RankBadge rank={position} active />
      <h2
        title={topic.name}
        className="comet-body-s-accented truncate leading-[18px] text-foreground-secondary"
      >
        {topic.name}
      </h2>
      {topic.is_new && <NewTag />}
    </div>
  </div>
);

export default TopicPanelHeader;
