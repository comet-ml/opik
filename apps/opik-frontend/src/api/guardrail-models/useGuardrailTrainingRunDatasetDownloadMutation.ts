import { useMutation } from "@tanstack/react-query";
import FileSaver from "file-saver";
import get from "lodash/get";
import { useToast } from "@/ui/use-toast";
import api, { GUARDRAIL_MODELS_REST_ENDPOINT } from "@/api/api";
import { getApiErrorMessage } from "@/lib/api-error";

type UseGuardrailTrainingRunDatasetDownloadMutationParams = {
  modelId: string;
  runId: string;
};

export const getTrainingRunDatasetFileName = (runId: string): string =>
  `train-${runId}.jsonl`;

const useGuardrailTrainingRunDatasetDownloadMutation = () => {
  const { toast } = useToast();

  return useMutation({
    mutationFn: async ({
      modelId,
      runId,
    }: UseGuardrailTrainingRunDatasetDownloadMutationParams) => {
      const { data } = await api.get<Blob>(
        `${GUARDRAIL_MODELS_REST_ENDPOINT}${modelId}/runs/${runId}/dataset`,
        { responseType: "blob" },
      );

      FileSaver.saveAs(data, getTrainingRunDatasetFileName(runId));
    },
    onError: (error) => {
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

export default useGuardrailTrainingRunDatasetDownloadMutation;
