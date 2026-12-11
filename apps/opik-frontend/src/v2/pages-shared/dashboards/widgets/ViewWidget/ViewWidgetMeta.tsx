import React, { useEffect, useState } from "react";
import { RefreshCw } from "lucide-react";
import OllieOwl from "@/icons/ollie-owl.svg?react";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { cn } from "@/lib/utils";
import { getTimeFromNow } from "@/lib/date";

export const OllieBadge: React.FC = () => (
  <TooltipWrapper content="Created with Ollie">
    <span className="flex size-4 shrink-0 items-center justify-center rounded bg-[color-mix(in_srgb,var(--color-ollie)_12%,transparent)]">
      <OllieOwl className="size-3 text-[var(--color-ollie)]" />
    </span>
  </TooltipWrapper>
);

type ComputedAgoProps = {
  timestamp: number;
  isFetching: boolean;
  onRefresh: () => void;
};

export const ComputedAgo: React.FC<ComputedAgoProps> = ({
  timestamp,
  isFetching,
  onRefresh,
}) => {
  const [, setTick] = useState(0);
  useEffect(() => {
    const id = setInterval(() => setTick((tick) => tick + 1), 30_000);
    return () => clearInterval(id);
  }, []);
  return (
    <>
      <span
        translate="no"
        className="comet-body-xs whitespace-nowrap text-light-slate"
      >
        computed {getTimeFromNow(new Date(timestamp).toISOString())}
      </span>
      <TooltipWrapper content="Refresh">
        <button
          type="button"
          className="flex size-4 items-center justify-center text-light-slate hover:text-foreground"
          onClick={onRefresh}
        >
          <RefreshCw className={cn("size-3", isFetching && "animate-spin")} />
        </button>
      </TooltipWrapper>
    </>
  );
};
