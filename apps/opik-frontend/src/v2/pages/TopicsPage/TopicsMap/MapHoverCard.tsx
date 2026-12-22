import React, { useId, useImperativeHandle, useRef, useState } from "react";
import { TopicStats } from "@/types/topics";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import TopicHoverCard from "@/v2/pages/TopicsPage/TopicsMap/TopicHoverCard";
import { TopicTrend } from "@/v2/pages/TopicsPage/helpers/trend";

// The card sits this far right of and below the cursor. Radix keeps a card attached to its anchor, so the gap
// below goes into the anchor point: an alignOffset on a zero-height anchor gets clamped back to 0.
const CURSOR_GAP = 12;

export type CardPoint = { x: number; y: number };

export type MapHoverCardHandle = {
  // At a point the card follows the cursor; at an element (a tile with keyboard focus) it sits next to it.
  show: (topicId: string, at: CardPoint | HTMLElement) => void;
  move: (at: CardPoint) => void;
  hide: () => void;
};

type MapHoverCardProps = {
  ref: React.Ref<MapHoverCardHandle>;
  topics: TopicStats[];
  trends: Record<string, TopicTrend>;
  labelledFrom?: string;
};

// One card for the whole map. Moving to another tile swaps its content while it stays open, so it does not
// close, mount again or replay its animation. A hover renders only this component, and the cursor point lives in
// a ref that the popover reads on every frame.
const MapHoverCard: React.FC<MapHoverCardProps> = ({
  ref,
  topics,
  trends,
  labelledFrom,
}) => {
  const cardId = useId();
  const [card, setCard] = useState<{ topicId: string; open: boolean }>();
  const anchor = useRef<CardPoint | HTMLElement>({ x: 0, y: 0 });
  const virtualRef = useRef({
    getBoundingClientRect: () =>
      anchor.current instanceof HTMLElement
        ? anchor.current.getBoundingClientRect()
        : new DOMRect(anchor.current.x, anchor.current.y + CURSOR_GAP, 0, 0),
  });
  // The tile with keyboard focus points at the card, so a screen reader reads it as the tile's description.
  const described = useRef<HTMLElement>(undefined);
  const describe = (tile?: HTMLElement) => {
    described.current?.removeAttribute("aria-describedby");
    tile?.setAttribute("aria-describedby", cardId);
    described.current = tile;
  };

  const hide = () => {
    describe();
    setCard((current) => current && { ...current, open: false });
  };
  useImperativeHandle(ref, () => ({
    show: (topicId, at) => {
      anchor.current = at;
      describe(at instanceof HTMLElement ? at : undefined);
      setCard({ topicId, open: true });
    },
    move: (at) => {
      if (!(anchor.current instanceof HTMLElement)) anchor.current = at;
    },
    hide,
  }));

  const index = topics.findIndex((topic) => topic.id === card?.topicId);
  const topic = topics[index];

  return (
    <Popover
      open={Boolean(card?.open && topic)}
      onOpenChange={(open) => !open && hide()}
    >
      <PopoverAnchor virtualRef={virtualRef} />
      <PopoverContent
        id={cardId}
        side="right"
        align="start"
        sideOffset={CURSOR_GAP}
        collisionPadding={8}
        updatePositionStrategy="always"
        onOpenAutoFocus={(event) => event.preventDefault()}
        onCloseAutoFocus={(event) => event.preventDefault()}
        // A tile's blur closes the card. Radix would also see the focus that opened it as outside and close it.
        onFocusOutside={(event) => event.preventDefault()}
        className="comet-body-xs pointer-events-none w-80 max-w-[calc(100vw-2rem)] overflow-hidden border-border p-0 shadow-[0_1px_2px_-1px_rgba(0,0,0,0.1),0_1px_3px_0_rgba(0,0,0,0.1)]"
      >
        {topic && (
          <TopicHoverCard
            topic={topic}
            position={index + 1}
            trend={trends[topic.id]}
            labelledFrom={labelledFrom}
          />
        )}
      </PopoverContent>
    </Popover>
  );
};

export default MapHoverCard;
