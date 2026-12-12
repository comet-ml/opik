import React from "react";

import { cn } from "@/lib/utils";
import DownloadTrainingRunDatasetButton from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DownloadTrainingRunDatasetButton";
import { formatTrainingDataset } from "@/lib/guardrail-models";
import { GuardrailTrainingRun } from "@/types/guardrails";

type TrainingRunDatasetProps = {
  run: GuardrailTrainingRun;
  className?: string;
};

const TrainingRunDataset: React.FunctionComponent<TrainingRunDatasetProps> = ({
  run,
  className,
}) => {
  const summary = formatTrainingDataset(run.metadata?.dataset);

  return (
    <div className={cn("flex flex-wrap items-center gap-2", className)}>
      {summary && (
        <span className="comet-body-xs text-light-slate">{summary}</span>
      )}
      <DownloadTrainingRunDatasetButton run={run} className="ml-auto" />
    </div>
  );
};

export default TrainingRunDataset;
