import React, { useCallback, useMemo, useRef, useState } from "react";
import { TopicStats } from "@/types/topics";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import TopicsMapCard from "@/v2/pages/TopicsPage/TopicsMapCard/TopicsMapCard";
import MapHoverCard, {
  MapHoverCardHandle,
} from "@/v2/pages/TopicsPage/TopicsMap/MapHoverCard";
import NoTopicRow from "@/v2/pages/TopicsPage/TopicsMap/NoTopicRow";
import QuietNote from "@/v2/pages/TopicsPage/TopicsMap/QuietNote";
import TopicCell from "@/v2/pages/TopicsPage/TopicsMap/TopicCell";
import TopicsSortMenu from "@/v2/pages/TopicsPage/TopicsMap/TopicsSortMenu";
import {
  MAP_GAP,
  MAP_HEIGHT,
  MIN_CELL_AREA,
} from "@/v2/pages/TopicsPage/TopicsMap/constants";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { getDaysBetween } from "@/v2/pages/TopicsPage/helpers/days";
import {
  formatUpdatedAgo,
  isTopicsStale,
  STALE_TOPICS_HINT,
} from "@/v2/pages/TopicsPage/helpers/format";
import { treemapLayout } from "@/v2/pages/TopicsPage/helpers/treemapLayout";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

type TopicsMapProps = {
  topics: TopicStats[];
  trends: Record<string, TopicTrend>;
  sort: TOPICS_SORT;
  onSortChange: (sort: TOPICS_SORT) => void;
  selectedId?: string;
  onSelect: (topicId: string) => void;
  // The side panel's id; without one a tile opens the panel as a dialog.
  panelId?: string;
  totalTraces: number;
  otherCount: number;
  lastRunAt?: string;
  // The first day with a labelled trace: the hover card's sparkline starts there.
  labelledFrom?: string;
  quietSince?: string | null;
  today: string;
  height?: number;
};

const TopicsMap: React.FC<TopicsMapProps> = ({
  topics,
  trends,
  sort,
  onSortChange,
  selectedId,
  onSelect,
  panelId,
  totalTraces,
  otherCount,
  lastRunAt,
  labelledFrom,
  quietSince,
  today,
  height = MAP_HEIGHT,
}) => {
  const [width, setWidth] = useState(0);
  const { ref } = useObserveResizeNode<HTMLUListElement>(
    useCallback((node) => setWidth(node.clientWidth), []),
  );

  const card = useRef<MapHoverCardHandle>(null);

  const rects = useMemo(
    () =>
      treemapLayout(
        topics.map((topic) => topic.count),
        {
          width,
          height,
          gap: MAP_GAP,
          minArea: MIN_CELL_AREA,
        },
      ),
    [topics, width, height],
  );

  return (
    <TopicsMapCard>
      <TopicsMapCard.Header
        label={lastRunAt && `Updated ${formatUpdatedAgo(lastRunAt)}`}
        labelWarning={
          lastRunAt && isTopicsStale(lastRunAt) ? STALE_TOPICS_HINT : undefined
        }
      >
        <TopicsSortMenu sort={sort} onSortChange={onSortChange} />
      </TopicsMapCard.Header>
      {quietSince && (
        <QuietNote
          since={quietSince}
          days={getDaysBetween(quietSince, today)}
        />
      )}
      <ul
        ref={ref}
        aria-label="Topics"
        className="relative w-full"
        style={{ height }}
        // The card closes when the pointer or focus leaves the map, not a tile, so the gaps between tiles keep it open.
        onPointerMove={(event) => {
          if (event.pointerType === "mouse")
            card.current?.move({ x: event.clientX, y: event.clientY });
        }}
        onPointerLeave={() => card.current?.hide()}
        onBlur={(event) => {
          if (!event.currentTarget.contains(event.relatedTarget))
            card.current?.hide();
        }}
      >
        {rects.map((rect, i) => {
          const topic = topics[i];
          return (
            <TopicCell
              key={topic.id}
              topic={topic}
              position={i + 1}
              trend={trends[topic.id]}
              rect={rect}
              selected={topic.id === selectedId}
              panelId={panelId}
              onSelect={onSelect}
              onCardShow={(topicId, at) => card.current?.show(topicId, at)}
              onCardHide={() => card.current?.hide()}
            />
          );
        })}
      </ul>
      <MapHoverCard
        ref={card}
        topics={topics}
        trends={trends}
        labelledFrom={labelledFrom}
      />
      <NoTopicRow
        count={otherCount}
        totalTraces={totalTraces}
        topicCount={topics.length}
      />
    </TopicsMapCard>
  );
};

export default TopicsMap;
