import React, { useEffect, useState } from "react";
import { Circle, CircleCheck, Loader2 } from "lucide-react";
import { cn } from "@/lib/utils";
import { getBuildStep } from "@/v2/pages/TopicsPage/helpers/buildSteps";
import { formatTraces } from "@/v2/pages/TopicsPage/helpers/format";

type FirstBuildStepsProps = {
  traces?: number;
  // When the build started (ms); before it is stored the build counts as just started.
  startedAt?: number;
};

const FirstBuildSteps: React.FC<FirstBuildStepsProps> = ({
  traces,
  startedAt,
}) => {
  const [now, setNow] = useState(Date.now);
  const { step, msToNext } = getBuildStep(now - (startedAt ?? now));

  // One timer, to the next step's start.
  useEffect(() => {
    if (msToNext === undefined) return;
    const timer = setTimeout(() => setNow(Date.now()), msToNext);
    return () => clearTimeout(timer);
  }, [msToNext]);

  const steps = [
    traces === undefined
      ? "Reading traces from the last 30 days"
      : `Reading ${formatTraces(traces)} from the last 30 days`,
    "Summarizing what users asked in each trace",
    "Grouping requests into up to 10 topics",
    "Naming each topic",
  ];

  return (
    <ol className="flex flex-col gap-2 text-left">
      {steps.map((text, index) => {
        const isDone = index < step;
        const isActive = index === step;
        return (
          <li
            key={text}
            className={cn(
              "comet-body-xs flex items-center gap-2",
              index > step ? "text-muted-slate" : "text-foreground",
            )}
            aria-current={isActive ? "step" : undefined}
          >
            {isDone ? (
              <CircleCheck className="size-4 shrink-0 text-success" />
            ) : isActive ? (
              <Loader2 className="size-4 shrink-0 animate-spin text-primary" />
            ) : (
              <Circle className="size-4 shrink-0 text-light-slate" />
            )}
            <span>{text}</span>
          </li>
        );
      })}
    </ol>
  );
};

export default FirstBuildSteps;
