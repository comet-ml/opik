import React, { useCallback } from "react";
import { Download } from "lucide-react";

import { Button } from "@/ui/button";
import useGuardrailTrainingRunDatasetDownloadMutation from "@/api/guardrail-models/useGuardrailTrainingRunDatasetDownloadMutation";
import { GuardrailTrainingRun } from "@/types/guardrails";

type DownloadTrainingRunDatasetButtonProps = {
  run: GuardrailTrainingRun;
  className?: string;
};

const DownloadTrainingRunDatasetButton: React.FunctionComponent<
  DownloadTrainingRunDatasetButtonProps
> = ({ run, className }) => {
  const { mutate: download, isPending } =
    useGuardrailTrainingRunDatasetDownloadMutation();
  const handleDownload = useCallback(
    () => download({ modelId: run.model_id, runId: run.id }),
    [download, run.model_id, run.id],
  );

  return (
    <Button
      variant="outline"
      size="2xs"
      className={className}
      onClick={handleDownload}
      disabled={isPending}
    >
      <Download className="mr-1 size-3" />
      Download dataset
    </Button>
  );
};

export default DownloadTrainingRunDatasetButton;
