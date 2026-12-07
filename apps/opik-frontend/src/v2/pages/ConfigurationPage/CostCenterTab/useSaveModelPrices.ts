import { useCallback } from "react";
import { AxiosError } from "axios";
import useModelPrices from "@/api/model-prices/useModelPrices";
import useModelPricesReplaceMutation from "@/api/model-prices/useModelPricesReplaceMutation";
import { useToast } from "@/ui/use-toast";
import {
  ModelPriceProblem,
  ModelPriceReplace,
  ModelPriceReplaceResult,
  SAVE_ERROR_MESSAGES,
  classifySaveError,
} from "@/lib/model-prices";

export type SaveOutcome =
  | { kind: "previewed"; result: ModelPriceReplaceResult }
  | { kind: "saved"; result: ModelPriceReplaceResult }
  | {
      kind: "invalid";
      errors: ModelPriceProblem[];
      warnings: ModelPriceProblem[];
    }
  | { kind: "conflict"; message: string }
  | { kind: "failed"; message: string };

export const SAVE_FAILURE_TITLE = "Prices not saved";

export const failureMessageOf = (outcome: SaveOutcome) =>
  outcome.kind === "conflict" || outcome.kind === "failed"
    ? outcome.message
    : undefined;

type SaveOptions = {
  toastFailures?: boolean;
  subject?: string;
};

const useSaveModelPrices = ({
  toastFailures = true,
  subject = "Prices",
}: SaveOptions = {}) => {
  const { toast } = useToast();
  const { refetch } = useModelPrices();
  const { mutateAsync, isPending } = useModelPricesReplaceMutation();

  const send = useCallback(
    async (
      request: ModelPriceReplace,
      dryRun: boolean,
      noteOf?: (result: ModelPriceReplaceResult) => string | undefined,
    ): Promise<SaveOutcome> => {
      try {
        const result = await mutateAsync({ request, dryRun });
        if (result.saved) {
          const saved = `${subject} saved as version ${result.version}`;
          const savedNote = noteOf?.(result);
          toast(
            savedNote
              ? { title: saved, description: savedNote }
              : { description: saved },
          );
          return { kind: "saved", result };
        }
        return { kind: "previewed", result };
      } catch (error) {
        const response = (error as AxiosError).response;
        const failure = classifySaveError(response?.status, response?.data);
        if (failure.kind === "invalid") {
          return { kind: "invalid", ...failure.problems };
        }
        if (failure.kind === "conflict") {
          await refetch();
        }
        const message =
          failure.kind === "unknown"
            ? (failure.message ?? SAVE_ERROR_MESSAGES.unknown)
            : SAVE_ERROR_MESSAGES[failure.kind];
        if (toastFailures) {
          toast({
            title: `${subject} not saved`,
            description: message,
            variant: "destructive",
          });
        }
        return {
          kind: failure.kind === "conflict" ? "conflict" : "failed",
          message,
        };
      }
    },
    [mutateAsync, refetch, toast, toastFailures, subject],
  );

  return { send, isSaving: isPending };
};

export default useSaveModelPrices;
