import React from "react";
import { cn } from "@/lib/utils";

type RankBadgeProps = {
  rank: number;
  active?: boolean;
  // The hover card's badge is the tile's at 14 px.
  small?: boolean;
};

const RankBadge: React.FC<RankBadgeProps> = ({
  rank,
  active = false,
  small = false,
}) => (
  <span
    className={cn(
      "flex shrink-0 items-center justify-center font-medium",
      small
        ? "h-3.5 min-w-3.5 rounded-[3.5px] px-[3.5px] text-[8.75px] leading-[14px]"
        : "h-4 min-w-4 rounded px-1 text-[10px] leading-4",
      active ? "bg-primary text-white" : "bg-border text-foreground",
    )}
    aria-hidden
  >
    {rank}
  </span>
);

export default RankBadge;
