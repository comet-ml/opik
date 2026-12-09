import React, { useCallback } from "react";
import dayjs from "dayjs";
import { Circle, CircleCheck, Download, Loader2 } from "lucide-react";

import { Button } from "@/ui/button";
import { cn } from "@/lib/utils";
import { formatDate } from "@/lib/date";
import useGuardrailTrainingRunDatasetDownload from "@/api/guardrail-models/useGuardrailTrainingRunDatasetDownload";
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

/** Today's times without the date, which the panel's other dates already carry. */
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
  /** The model already serves a completed run, which this one replaces when it completes. */
  isRetrain: boolean;
  className?: string;
};

/**
 * The run in flight, as the stages it moves through, each from what the backend recorded: the
 * upload, opik-inference accepting it, a machine starting on it. The live line is the one
 * opik-inference reported last, under the stage it describes. No fraction and no estimate: the
 * service reports a stage, so a bar or an ETA would be an invented number.
 */
const TrainingRunProgress: React.FunctionComponent<
  TrainingRunProgressProps
> = ({ run, isRetrain, className }) => {
  const { mutate: download, isPending } =
    useGuardrailTrainingRunDatasetDownload();
  const handleDownload = useCallback(
    () => download({ modelId: run.model_id, runId: run.id }),
    [download, run.model_id, run.id],
  );

  const steps = getTrainingRunSteps(run);
  const dataset = formatTrainingDataset(run.metadata?.dataset);

  return (
    <div className={cn("rounded-md border border-border", className)}>
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1 px-4 pt-3">
        <h2 className="comet-title-xs">Current training</h2>
        {run.attempt > 1 && (
          <span className="comet-body-xs text-light-slate">
            Attempt {run.attempt}
          </span>
        )}
        <span className="comet-body-xs ml-auto text-light-slate">
          Started by {run.created_by}
        </span>
      </div>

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
        <Button
          variant="outline"
          size="2xs"
          className="ml-auto"
          onClick={handleDownload}
          disabled={isPending}
        >
          <Download className="mr-1 size-3" />
          Download dataset
        </Button>
      </div>
    </div>
  );
};

export default TrainingRunProgress;
