import React, { useRef } from "react";
import { ChartPie, Eye } from "lucide-react";
import { TopicStats } from "@/types/topics";
import { cn } from "@/lib/utils";
import NewTag from "@/v2/pages/TopicsPage/Topic/NewTag";
import RankBadge from "@/v2/pages/TopicsPage/Topic/RankBadge";
import TopicMetric from "@/v2/pages/TopicsPage/TopicsMap/TopicMetric";
import useDropOverflow from "@/v2/pages/TopicsPage/TopicsMap/useDropOverflow";
import { CardPoint } from "@/v2/pages/TopicsPage/TopicsMap/MapHoverCard";
import {
  CELL_CONTENT,
  getCellContent,
  getNameLines,
} from "@/v2/pages/TopicsPage/helpers/cellContent";
import { TreemapRect } from "@/v2/pages/TopicsPage/helpers/treemapLayout";
import {
  describeTopicTile,
  formatShareChip,
  formatTileChange,
  formatTopicDate,
} from "@/v2/pages/TopicsPage/helpers/format";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

type TopicCellProps = {
  topic: TopicStats;
  position: number;
  trend?: TopicTrend;
  rect: TreemapRect;
  selected: boolean;
  panelId?: string;
  onSelect: (topicId: string) => void;
  onCardShow: (topicId: string, at: CardPoint | HTMLElement) => void;
  onCardHide: () => void;
};

const TopicCell: React.FC<TopicCellProps> = ({
  topic,
  position,
  trend,
  rect,
  selected,
  panelId,
  onSelect,
  onCardShow,
  onCardHide,
}) => {
  const buttonRef = useRef<HTMLButtonElement>(null);
  const content = getCellContent(rect);
  const share = `${formatShareChip(topic.share)} share`;
  const change = formatTileChange(trend);
  const date = formatTopicDate(topic.born);
  const nameLines = getNameLines(rect);
  // Date first, then the share; rank and name always stay, so a third name line pushes them out. Measure again when
  // the size or any shown text changes.
  useDropOverflow(
    buttonRef,
    rect.width,
    rect.height,
    [topic.name, topic.is_new, share, change, date].join("|"),
  );

  return (
    <li
      className="absolute"
      style={{
        left: rect.x,
        top: rect.y,
        width: rect.width,
        height: rect.height,
      }}
    >
      <button
        ref={buttonRef}
        type="button"
        // A mouse opens the card at the cursor at once, keyboard focus next to the tile; a touch never opens it,
        // so a tap only selects the topic.
        onPointerEnter={(event) => {
          if (event.pointerType === "mouse")
            onCardShow(topic.id, { x: event.clientX, y: event.clientY });
        }}
        onFocus={(event) => {
          if (event.currentTarget.matches(":focus-visible"))
            onCardShow(topic.id, event.currentTarget);
        }}
        onClick={() => {
          onCardHide();
          onSelect(topic.id);
        }}
        aria-current={selected ? "true" : undefined}
        aria-controls={panelId}
        aria-haspopup={panelId ? undefined : "dialog"}
        aria-label={describeTopicTile(topic, position, trend)}
        className={cn(
          "flex size-full flex-col items-start overflow-hidden rounded border p-2 text-left outline-none transition-colors focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-ring",
          selected
            ? "border-primary bg-primary-100 shadow-[0_1px_1px_rgba(0,0,0,0.1),0_1px_1.5px_rgba(0,0,0,0.1)]"
            : "border-border bg-soft-background hover:border-primary",
        )}
      >
        <RankBadge rank={position} active={selected} />
        {content !== CELL_CONTENT.badge && (
          <span className="flex w-full min-w-0 items-start gap-1 pt-1">
            <span
              className={cn(
                "comet-body-xs-accented min-w-0 break-words text-foreground",
                nameLines === 3 ? "line-clamp-3" : "line-clamp-2",
              )}
            >
              {topic.name}
            </span>
            {topic.is_new && <NewTag />}
          </span>
        )}
        {content === CELL_CONTENT.full && (
          <span className="flex w-full flex-wrap gap-x-1.5 gap-y-0.5 py-0.5">
            <span data-drop="2">
              <TopicMetric icon={ChartPie}>
                <span>{share}</span>
                {change && <span>{` (${change})`}</span>}
              </TopicMetric>
            </span>
            <span data-drop="1">
              <TopicMetric icon={Eye}>{date}</TopicMetric>
            </span>
          </span>
        )}
      </button>
    </li>
  );
};

export default TopicCell;
