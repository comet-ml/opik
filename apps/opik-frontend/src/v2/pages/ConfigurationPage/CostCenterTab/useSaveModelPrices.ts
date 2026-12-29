import { useCallback } from "react";
import { AxiosError } from "axios";
import useModelPriceCatalog from "@/api/model-prices/useModelPriceCatalog";
import useModelPricesReplaceMutation from "@/api/model-prices/useModelPricesReplaceMutation";
import { useToast } from "@/ui/use-toast";
import {
  ModelPriceProblem,
  ModelPriceReplace,
  ModelPriceReplaceResult,
  SAVE_ERROR_MESSAGES,
  classifySaveError,
  organizationListOf,
  withUnratedFieldsDropped,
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

const SAVED_MESSAGE = "A new version is saved.";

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
  const { data: catalog, refetch } = useModelPriceCatalog();
  const { mutateAsync, isPending } = useModelPricesReplaceMutation();

  const send = useCallback(
    async (
      request: ModelPriceReplace,
      dryRun: boolean,
    ): Promise<SaveOutcome> => {
      // A caller that sends fields decides them itself, and may match the backend's problems to them by place.
      const sent =
        catalog && !request.fields
          ? withUnratedFieldsDropped(request, organizationListOf(catalog))
          : request;
      try {
        const result = await mutateAsync({ request: sent, dryRun });
        if (result.saved) {
          toast({ description: SAVED_MESSAGE });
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
    [catalog, mutateAsync, refetch, toast, toastFailures, subject],
  );

  return { send, isSaving: isPending };
};

export default useSaveModelPrices;
