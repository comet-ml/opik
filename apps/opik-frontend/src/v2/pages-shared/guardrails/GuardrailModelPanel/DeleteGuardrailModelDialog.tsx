import React, { useCallback } from "react";

import { useToast } from "@/ui/use-toast";
import { getApiErrorMessage } from "@/lib/api-error";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import useGuardrailModelDeleteMutation from "@/api/guardrail-models/useGuardrailModelDeleteMutation";
import { GuardrailModel } from "@/types/guardrails";

type DeleteGuardrailModelDialogProps = {
  model: GuardrailModel;
  open: boolean;
  setOpen: (open: boolean) => void;
  onDeleted?: () => void;
};

/**
 * One confirmation, from the row menu or from the model's panel. The backend refuses the delete
 * while a policy rule names the model, so the dialog promises nothing about those: a 409 is shown
 * as the backend words it.
 */
const DeleteGuardrailModelDialog: React.FunctionComponent<
  DeleteGuardrailModelDialogProps
> = ({ model, open, setOpen, onDeleted }) => {
  const { toast } = useToast();
  const { mutate } = useGuardrailModelDeleteMutation();

  const handleConfirm = useCallback(() => {
    mutate(
      { modelId: model.id },
      {
        onSuccess: () => {
          toast({
            title: "Model deleted",
            description: `"${model.name}" and its training data have been removed.`,
          });
          onDeleted?.();
        },
        onError: (error) => {
          toast({
            title: "Model could not be deleted",
            description: getApiErrorMessage(
              error,
              "Failed to delete the model",
            ),
            variant: "destructive",
          });
        },
      },
    );
  }, [mutate, model, onDeleted, toast]);

  return (
    <ConfirmDialog
      open={open}
      setOpen={setOpen}
      onConfirm={handleConfirm}
      title="Delete model"
      description={`Deleting "${model.name}" removes the model, its training runs and their datasets. A run still training is cancelled. This action can't be undone.`}
      confirmText="Delete model"
      confirmButtonVariant="destructive"
    />
  );
};

export default DeleteGuardrailModelDialog;
