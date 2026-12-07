import { useMutation } from "@tanstack/react-query";
import FileSaver from "file-saver";
import get from "lodash/get";
import { useToast } from "@/ui/use-toast";
import api, { GUARDRAIL_MODELS_REST_ENDPOINT } from "@/api/api";
import { getApiErrorMessage } from "@/lib/api-error";

type UseGuardrailTrainingRunDatasetDownloadParams = {
  modelId: string;
  runId: string;
};

export const getTrainingRunDatasetFileName = (runId: string): string =>
  `train-${runId}.jsonl`;

/**
 * Saves the JSON Lines a run trained on, as `train-<runId>.jsonl`. Asked for with the run's own id
 * even when the run reused an earlier run's file: the server resolves that. A mutation, not a
 * query: a download is an action, and the bytes are not worth caching.
 */
const useGuardrailTrainingRunDatasetDownload = () => {
  const { toast } = useToast();

  return useMutation({
    mutationFn: async ({
      modelId,
      runId,
    }: UseGuardrailTrainingRunDatasetDownloadParams) => {
      const { data } = await api.get<Blob>(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}/runs/${runId}/dataset`,
        { responseType: "blob" },
      );

      FileSaver.saveAs(data, getTrainingRunDatasetFileName(runId));
    },
    onError: (error) => {
      // The model is gone, or the file is: the run keeps its stats, the file is not kept forever.
      const isGone = get(error, ["response", "status"]) === 404;

      toast({
        title: "Dataset could not be downloaded",
        description: isGone
          ? "The dataset is no longer available."
          : getApiErrorMessage(error, "Failed to download the dataset"),
        variant: "destructive",
      });
    },
  });
};

export default useGuardrailTrainingRunDatasetDownload;
