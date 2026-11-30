import React from "react";
import { Check, LoaderCircle, TriangleAlert } from "lucide-react";

type TimelineStepProps = {
  number?: number;
  isLast?: boolean;
  completed?: boolean;
  pending?: boolean;
  warning?: boolean;
  compact?: boolean;
  children: React.ReactNode;
};

const renderMarker = ({
  number,
  completed,
  pending,
  warning,
}: Omit<TimelineStepProps, "children" | "isLast" | "compact">) => {
  if (completed) {
    return (
      <div className="flex size-4 shrink-0 items-center justify-center rounded-full bg-primary">
        <Check className="size-2.5 text-primary-foreground" />
      </div>
    );
  }

  if (warning) {
    return (
      <div className="flex size-4 shrink-0 items-center justify-center">
        <TriangleAlert className="size-3.5 text-amber-500" />
      </div>
    );
  }

  if (number != null) {
    return (
      <div className="flex size-4 shrink-0 items-center justify-center rounded-full border border-[var(--timeline-connector)] text-[8px] font-semibold text-[var(--timeline-connector)]">
        {number}
      </div>
    );
  }

  if (pending) {
    return (
      <div className="size-4 shrink-0 rounded-full border border-[var(--timeline-connector)]" />
    );
  }

  return (
    <div className="relative flex size-4 shrink-0 items-center justify-center">
      <div className="absolute inset-0 animate-ping rounded-full bg-primary/20" />
      <LoaderCircle className="relative size-3.5 animate-spin text-primary" />
    </div>
  );
};

const TimelineStep: React.FC<TimelineStepProps> = ({
  isLast,
  compact,
  children,
  ...marker
}) => (
  <div className="flex gap-3">
    <div className="flex flex-col items-center pt-0.5">
      {renderMarker(marker)}
      {!isLast && (
        <div className="w-px flex-1 bg-[var(--timeline-connector)] opacity-50" />
      )}
    </div>
    <div className={compact ? "flex-1 pb-3" : "flex-1 pb-6"}>{children}</div>
  </div>
);

export default TimelineStep;
