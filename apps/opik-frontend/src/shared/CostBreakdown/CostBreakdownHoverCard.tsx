import React, { useEffect, useRef } from "react";
import { HoverCard, HoverCardContent, HoverCardTrigger } from "@/ui/hover-card";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import CostBreakdownContent from "./CostBreakdownContent";
import { CostBreakdownTarget, costOfTarget } from "./types";

// The card opens whenever the mouse rests on a cost, also on its way across a table, so only a card kept open this
// long counts as a look.
const COUNT_OPEN_AFTER_MS = 1000;

type CostBreakdownHoverCardProps = {
  target?: CostBreakdownTarget;
  tooltip: string;
  children: React.ReactElement;
};

export const hasCostBreakdown = (target?: CostBreakdownTarget) =>
  !!target && costOfTarget(target) > 0;

const CostBreakdownHoverCard: React.FC<CostBreakdownHoverCardProps> = ({
  target,
  tooltip,
  children,
}) => {
  const hasBreakdown = hasCostBreakdown(target);
  const countOpenTimer = useRef<ReturnType<typeof setTimeout> | undefined>(
    undefined,
  );

  useEffect(() => () => clearTimeout(countOpenTimer.current), []);

  if (!target || !hasBreakdown) {
    return <TooltipWrapper content={tooltip}>{children}</TooltipWrapper>;
  }

  const handleOpenChange = (open: boolean) => {
    clearTimeout(countOpenTimer.current);
    if (!open) return;
    countOpenTimer.current = setTimeout(
      () =>
        trackEvent(OpikEvent.COST_BREAKDOWN_OPENED, {
          entity_type: target.kind,
        }),
      COUNT_OPEN_AFTER_MS,
    );
  };

  return (
    <HoverCard openDelay={400} onOpenChange={handleOpenChange}>
      <HoverCardTrigger asChild>{children}</HoverCardTrigger>
      <HoverCardContent
        side="bottom"
        align="start"
        collisionPadding={16}
        className="flex max-h-[min(70vh,var(--radix-hover-card-content-available-height))] w-[460px] max-w-[calc(100vw-32px)] flex-col p-0"
        onClick={(event) => event.stopPropagation()}
      >
        <CostBreakdownContent target={target} />
      </HoverCardContent>
    </HoverCard>
  );
};

export default CostBreakdownHoverCard;
