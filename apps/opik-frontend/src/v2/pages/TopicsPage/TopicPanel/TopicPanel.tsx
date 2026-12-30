import React from "react";
import { ChartNoAxesColumn, Clock } from "lucide-react";
import { TopicStats } from "@/types/topics";
import { cn } from "@/lib/utils";
import TopicChanges from "@/v2/pages/TopicsPage/TopicPanel/TopicChanges";
import TopicKpis from "@/v2/pages/TopicsPage/TopicPanel/TopicKpis";
import TopicMetaChip from "@/v2/pages/TopicsPage/TopicPanel/TopicMetaChip";
import TopicOccurrence from "@/v2/pages/TopicsPage/TopicPanel/TopicOccurrence";
import TopicPanelHeader from "@/v2/pages/TopicsPage/TopicPanel/TopicPanelHeader";
import TopicSampleTraces from "@/v2/pages/TopicsPage/TopicPanel/TopicSampleTraces";
import TopicSection from "@/v2/pages/TopicsPage/TopicPanel/TopicSection";
import { SORT_LABELS, TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { formatTopicDate } from "@/v2/pages/TopicsPage/helpers/format";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

type TopicPanelProps = {
  id: string;
  topic: TopicStats;
  trend?: TopicTrend;
  position: number;
  // Selected by the page, not by a click or a link.
  isDefault?: boolean;
  sort: TOPICS_SORT;
  projectId: string;
  windowFrom: string;
  labelledFrom?: string;
  // In the small-screen drawer the panel fills it, with no card around it.
  inDrawer?: boolean;
};

const TopicPanel: React.FC<TopicPanelProps> = ({
  id,
  topic,
  trend,
  position,
  isDefault = false,
  sort,
  projectId,
  windowFrom,
  labelledFrom,
  inDrawer = false,
}) => (
  <section
    id={id}
    aria-label={`Topic ${topic.name}`}
    className={cn(
      "flex min-w-0 flex-col overflow-hidden bg-background",
      !inDrawer && "rounded-md border",
    )}
  >
    <TopicPanelHeader topic={topic} position={position} />
    <div className="flex flex-col gap-3 px-4 pb-4 pt-3">
      <div className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1 px-0.5 pt-0.5">
          <TopicMetaChip icon={ChartNoAxesColumn}>
            {`#${position} by ${SORT_LABELS[sort].toLowerCase()}`}
          </TopicMetaChip>
          <TopicMetaChip icon={Clock}>
            {`Topic created ${formatTopicDate(topic.born)}`}
          </TopicMetaChip>
        </div>
        <TopicChanges topic={topic} trend={trend} />
      </div>
      <TopicKpis topic={topic} trend={trend} projectId={projectId} />
      <TopicSection title="Summary" className="pb-3 pt-2">
        <p className="comet-body-xs text-foreground">{topic.definition}</p>
      </TopicSection>
      <TopicOccurrence topic={topic} labelledFrom={labelledFrom} />
      <TopicSampleTraces
        topic={topic}
        isDefault={isDefault}
        projectId={projectId}
        windowFrom={windowFrom}
      />
    </div>
  </section>
);

export default TopicPanel;
