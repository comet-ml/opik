import React from "react";
import ProgressBar from "@/shared/ProgressBar/ProgressBar";
import { cn } from "@/lib/utils";
import { formatTraceCount } from "@/v2/pages/TopicsPage/helpers/format";

const PROGRESS_LABEL = "Traces in the last 30 days";

type TracesProgressProps = {
  traces: number;
  minTraces: number;
  // wide: the empty state's bar, the block's full width with a plain count and a light track.
  variant?: "default" | "wide";
};

// The bar is full past the threshold; the numbers stay as they are ("104/100"), as in the design.
const TracesProgress: React.FC<TracesProgressProps> = ({
  traces,
  minTraces,
  variant = "default",
}) => (
  <div
    className={cn(
      "flex w-full flex-col gap-1.5",
      variant === "default" && "max-w-[320px]",
    )}
  >
    <div className="comet-body-xs flex items-center justify-between gap-2 text-muted-slate">
      <span>{PROGRESS_LABEL}</span>
      <span
        className={
          variant === "default"
            ? "comet-body-xs-accented text-foreground"
            : undefined
        }
      >
        {`${formatTraceCount(traces)}/${formatTraceCount(minTraces)}`}
      </span>
    </div>
    <div
      role="progressbar"
      aria-valuemin={0}
      aria-valuemax={minTraces}
      aria-valuenow={Math.min(traces, minTraces)}
      aria-label={PROGRESS_LABEL}
    >
      <ProgressBar
        value={minTraces > 0 ? Math.min(100, (traces / minTraces) * 100) : 0}
        className={cn("w-full", variant === "wide" && "bg-secondary")}
      />
    </div>
  </div>
);

export default TracesProgress;
