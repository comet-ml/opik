import React, { useCallback } from "react";
import { Download } from "lucide-react";

import { Button } from "@/ui/button";
import { cn } from "@/lib/utils";
import useGuardrailTrainingRunDatasetDownload from "@/api/guardrail-models/useGuardrailTrainingRunDatasetDownload";
import { formatTrainingDataset } from "@/lib/guardrail-models";
import { GuardrailTrainingRun } from "@/types/guardrails";

type TrainingRunDatasetProps = {
  run: GuardrailTrainingRun;
  className?: string;
};

/**
 * What a run trained on: the dataset's stats, when the backend recorded them, and the file to
 * download. Nothing about how the model did on it: the data-science side is kept out of the UI on
 * purpose, so a member sees the status, the data, and no numbers to second-guess.
 */
const TrainingRunDataset: React.FunctionComponent<TrainingRunDatasetProps> = ({
  run,
  className,
}) => {
  const { mutate: download, isPending } =
    useGuardrailTrainingRunDatasetDownload();
  const summary = formatTrainingDataset(run.metadata?.dataset);

  const handleDownload = useCallback(
    () => download({ modelId: run.model_id, runId: run.id }),
    [download, run.model_id, run.id],
  );

  return (
    <div className={cn("flex flex-wrap items-center gap-2", className)}>
      {summary && (
        <span className="comet-body-xs text-light-slate">{summary}</span>
      )}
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
  );
};

export default TrainingRunDataset;
