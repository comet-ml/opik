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
  onConfirmed?: () => void;
};

const DeleteGuardrailModelDialog: React.FunctionComponent<
  DeleteGuardrailModelDialogProps
> = ({ model, open, setOpen, onConfirmed }) => {
  const { toast } = useToast();
  const { mutateAsync } = useGuardrailModelDeleteMutation();

  // The caller may close what it is in before the request ends, so the outcome is awaited here
  // rather than handed to mutate callbacks that an unmounted dialog would drop.
  const handleConfirm = useCallback(async () => {
    onConfirmed?.();
    try {
      await mutateAsync({ modelId: model.id });
    } catch (error) {
      toast({
        title: "Model could not be deleted",
        description: getApiErrorMessage(error, "Failed to delete the model"),
        variant: "destructive",
      });
      return;
    }
    toast({
      title: "Model deleted",
      description: `"${model.name}" and its training data have been removed.`,
    });
  }, [mutateAsync, model, onConfirmed, toast]);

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
