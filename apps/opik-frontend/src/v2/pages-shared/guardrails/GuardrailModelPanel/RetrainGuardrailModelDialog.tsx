import React, { useCallback, useEffect, useRef, useState } from "react";
import { HttpStatusCode } from "axios";
import get from "lodash/get";

import { Button } from "@/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import { FormErrorSkeleton } from "@/ui/form";
import { Spinner } from "@/ui/spinner";
import { useToast } from "@/ui/use-toast";
import { getApiErrorMessage } from "@/lib/api-error";
import { validateTrainingDatasetFile } from "@/lib/file";
import useGuardrailModelRetrainMutation from "@/api/guardrail-models/useGuardrailModelRetrainMutation";
import TrainingDatasetDropzone from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingDatasetDropzone";
import { FILE_REQUIRED_MESSAGE } from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";
import {
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
  GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE,
} from "@/constants/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

type RetrainGuardrailModelDialogProps = {
  model: GuardrailModel;
  open: boolean;
  setOpen: (open: boolean) => void;
};

/**
 * A new training of the model on a new dataset, with the model's current prompt. The run that is
 * serving keeps serving until the new one completes; a retrain while a run is in flight is a 409.
 */
const RetrainGuardrailModelDialog: React.FunctionComponent<
  RetrainGuardrailModelDialogProps
> = ({ model, open, setOpen }) => {
  const { toast } = useToast();
  const { mutate, isPending } = useGuardrailModelRetrainMutation();

  const [file, setFile] = useState<File | undefined>(undefined);
  const [fileErrors, setFileErrors] = useState<string[] | undefined>(undefined);
  const [formError, setFormError] = useState<string | undefined>(undefined);

  useEffect(() => {
    if (!open) return;
    setFile(undefined);
    setFileErrors(undefined);
    setFormError(undefined);
  }, [open]);

  // Each pick is numbered, so the check of a file picked earlier cannot land on a later one; the
  // file is cleared at once, so Start training waits for the check.
  const pickRef = useRef(0);
  const [isValidating, setIsValidating] = useState(false);

  const handleFileSelect = useCallback(async (picked: File | undefined) => {
    const pick = ++pickRef.current;
    setFile(undefined);
    setFileErrors(undefined);
    if (!picked) {
      setIsValidating(false);
      return;
    }

    setIsValidating(true);
    const { file: accepted, errors } = await validateTrainingDatasetFile(
      picked,
      {
        maxSizeMB: GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
        maxTextLength: GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
      },
    );
    if (pick !== pickRef.current) return;
    setIsValidating(false);
    setFile(accepted);
    setFileErrors(errors);
  }, []);

  const handleSubmit = useCallback(() => {
    if (!file) {
      setFileErrors([FILE_REQUIRED_MESSAGE]);
      return;
    }
    setFormError(undefined);

    mutate(
      { modelId: model.id, file },
      {
        onSuccess: () => {
          setOpen(false);
          toast({
            title: "Training started",
            description: `"${model.name}" keeps serving its current run until the new one completes.`,
          });
        },
        onError: (error) => {
          const status = get(error, ["response", "status"]);
          // The rows the server refused, line by line, against the file they are about.
          if (status === HttpStatusCode.BadRequest) {
            setFileErrors(
              getApiErrorMessage(error, "The file was refused").split("\n"),
            );
            return;
          }
          setFormError(
            status === HttpStatusCode.Conflict
              ? GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE
              : getApiErrorMessage(error, "Failed to start the training"),
          );
        },
      },
    );
  }, [file, model, mutate, setOpen, toast]);

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle>Retrain model</DialogTitle>
          <DialogDescription>
            A new training of &quot;{model.name}&quot; on this dataset, with its
            current prompt. The run serving today keeps serving until the new
            one completes.
          </DialogDescription>
        </DialogHeader>
        <TrainingDatasetDropzone
          file={file}
          errors={fileErrors}
          onFileSelect={handleFileSelect}
          disabled={isPending}
        />
        {formError && <FormErrorSkeleton>{formError}</FormErrorSkeleton>}
        <DialogFooter>
          <Button
            type="button"
            variant="outline"
            onClick={() => setOpen(false)}
            disabled={isPending}
          >
            Cancel
          </Button>
          <Button
            type="button"
            onClick={handleSubmit}
            disabled={
              isPending || isValidating || !file || Boolean(fileErrors?.length)
            }
          >
            {isPending && <Spinner size="small" className="mr-2" />}
            Start training
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
};

export default RetrainGuardrailModelDialog;
