import React from "react";
import dayjs from "dayjs";
import { Circle, CircleCheck, Loader2 } from "lucide-react";

import { cn } from "@/lib/utils";
import { formatDate } from "@/lib/date";
import DownloadTrainingRunDatasetButton from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DownloadTrainingRunDatasetButton";
import {
  TrainingRunStep,
  TrainingRunStepStatus,
  formatTrainingDataset,
  getTrainingRunSteps,
} from "@/lib/guardrail-models";
import { GuardrailTrainingRun } from "@/types/guardrails";

const STEP_ICONS: Record<TrainingRunStepStatus, React.ReactNode> = {
  done: <CircleCheck className="size-4 shrink-0 text-success" />,
  active: <Loader2 className="size-4 shrink-0 animate-spin text-primary" />,
  pending: <Circle className="size-4 shrink-0 text-light-slate" />,
};

const formatStepTime = (value: string): string =>
  dayjs(value).isSame(dayjs(), "day")
    ? formatDate(value, { format: "h:mm A" })
    : formatDate(value);

const getStepTitle = (step: TrainingRunStep, isRetrain: boolean): string => {
  switch (step.key) {
    case "dataset":
      return "Dataset uploaded";
    case "queue":
      // Not accepted yet: the backend keeps submitting it until opik-inference takes it.
      return step.submitted
        ? "Queued for training"
        : "Waiting for the training service";
    case "training":
      return "Training";
    case "ready":
      return isRetrain ? "Replaces the serving run" : "Ready to use in a rule";
  }
};

type TrainingRunProgressProps = {
  run: GuardrailTrainingRun;
  isRetrain: boolean;
  className?: string;
};

const TrainingRunProgress: React.FunctionComponent<
  TrainingRunProgressProps
> = ({ run, isRetrain, className }) => {
  const steps = getTrainingRunSteps(run);
  const dataset = formatTrainingDataset(run.metadata?.dataset);
  const activeStep = steps.find((step) => step.status === "active");

  return (
    <div className={cn("rounded-md border border-border", className)}>
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1 px-4 pt-3">
        <h2 className="comet-title-xs">Current run</h2>
        {run.attempt > 1 && (
          <span className="comet-body-xs text-light-slate">
            Attempt {run.attempt}
          </span>
        )}
        <span className="comet-body-xs ml-auto text-light-slate">
          Started by {run.created_by}
        </span>
      </div>

      <span className="sr-only" role="status">
        {activeStep ? getStepTitle(activeStep, isRetrain) : ""}
      </span>
      <ol className="flex flex-col gap-2.5 px-4 py-3">
        {steps.map((step) => (
          <li
            key={step.key}
            className="flex items-start gap-2"
            aria-current={step.status === "active" ? "step" : undefined}
          >
            <span className="mt-0.5">{STEP_ICONS[step.status]}</span>
            <div className="flex min-w-0 flex-1 flex-col">
              <div className="flex items-baseline gap-2">
                <span
                  className={cn(
                    "comet-body-s",
                    step.status === "pending"
                      ? "text-muted-slate"
                      : "text-foreground",
                    step.status === "active" && "comet-body-s-accented",
                  )}
                >
                  {getStepTitle(step, isRetrain)}
                </span>
                {step.at && (
                  <span className="comet-body-xs ml-auto shrink-0 text-light-slate">
                    {formatStepTime(step.at)}
                  </span>
                )}
              </div>
              {step.key === "dataset" && dataset && (
                <span className="comet-body-xs text-light-slate">
                  {dataset}
                </span>
              )}
              {step.detail && (
                <span className="comet-body-xs break-words text-light-slate">
                  {step.detail}
                </span>
              )}
            </div>
          </li>
        ))}
      </ol>

      <div className="flex flex-wrap items-center gap-2 border-t border-border px-4 py-2.5">
        <span className="comet-body-xs text-light-slate">
          {isRetrain
            ? "The model keeps serving its last completed run until then. Training continues if you close this panel."
            : "Training continues if you close this panel."}
        </span>
        <DownloadTrainingRunDatasetButton run={run} className="ml-auto" />
      </div>
    </div>
  );
};

export default TrainingRunProgress;
