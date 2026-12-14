import React, { useCallback, useEffect, useState } from "react";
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
import useGuardrailModelRetrainMutation from "@/api/guardrail-models/useGuardrailModelRetrainMutation";
import TrainingDatasetDropzone from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingDatasetDropzone";
import { TrainingDatasetValidation } from "@/lib/guardrail-models";
import useLatestFilePick from "@/v2/pages-shared/guardrails/GuardrailModelPanel/useLatestFilePick";
import { FILE_REQUIRED_MESSAGE } from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";
import { GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE } from "@/constants/guardrail-models";
import { isModelUsable } from "@/lib/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

type RetrainGuardrailModelDialogProps = {
  model: GuardrailModel;
  open: boolean;
  setOpen: (open: boolean) => void;
};

const RetrainGuardrailModelDialog: React.FunctionComponent<
  RetrainGuardrailModelDialogProps
> = ({ model, open, setOpen }) => {
  const { toast } = useToast();
  const { mutate, isPending } = useGuardrailModelRetrainMutation();
  const isUsable = isModelUsable(model);

  const [file, setFile] = useState<File | undefined>(undefined);
  const [fileErrors, setFileErrors] = useState<string[] | undefined>(undefined);
  const [formError, setFormError] = useState<string | undefined>(undefined);

  useEffect(() => {
    if (!open) return;
    setFile(undefined);
    setFileErrors(undefined);
    setFormError(undefined);
  }, [open]);

  const applyPick = useCallback(
    ({ file: picked, errors }: TrainingDatasetValidation) => {
      setFile(picked);
      setFileErrors(errors);
    },
    [],
  );
  const { handleFileSelect, isValidating } = useLatestFilePick(applyPick, open);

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
            description: isUsable
              ? `"${model.name}" keeps serving its current run until the new one completes.`
              : `"${model.name}" can be used in a rule once the new run completes.`,
          });
        },
        onError: (error) => {
          const status = get(error, ["response", "status"]);
          if (status === HttpStatusCode.BadRequest) {
            setFileErrors(
              getApiErrorMessage(error, "The file was refused").split("\n"),
            );
            return;
          }
          setFormError(
            status === HttpStatusCode.Conflict
              ? GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE
              : getApiErrorMessage(error, "Failed to start the run"),
          );
        },
      },
    );
  }, [file, model, isUsable, mutate, setOpen, toast]);

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!isPending) setOpen(next);
      }}
    >
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle>Retrain model</DialogTitle>
          <DialogDescription>
            A new run of &quot;{model.name}&quot; on this dataset, with its
            current prompt.{" "}
            <span>
              {isUsable
                ? "The run serving today keeps serving until the new one completes."
                : "A rule can use the model once it completes."}
            </span>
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
