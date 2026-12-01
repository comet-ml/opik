import React, { useEffect, useState } from "react";
import { Circle, CircleCheck, Loader2 } from "lucide-react";
import { cn } from "@/lib/utils";
import { getBuildStep } from "@/v2/pages/TopicsPage/helpers/buildSteps";
import { formatTraces } from "@/v2/pages/TopicsPage/helpers/format";

type StepStatus = "done" | "active" | "pending";

const STEP_ICONS: Record<StepStatus, React.ReactNode> = {
  done: <CircleCheck className="size-4 shrink-0 text-success" />,
  active: <Loader2 className="size-4 shrink-0 animate-spin text-primary" />,
  pending: <Circle className="size-4 shrink-0 text-light-slate" />,
};

const getStepStatus = (index: number, activeStep: number): StepStatus => {
  if (index < activeStep) return "done";
  if (index === activeStep) return "active";
  return "pending";
};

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
        const status = getStepStatus(index, step);
        return (
          <li
            key={text}
            className={cn(
              "comet-body-xs flex items-center gap-2",
              status === "pending" ? "text-muted-slate" : "text-foreground",
            )}
            aria-current={status === "active" ? "step" : undefined}
          >
            {STEP_ICONS[status]}
            <span>{text}</span>
          </li>
        );
      })}
    </ol>
  );
};

export default FirstBuildSteps;
