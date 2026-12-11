import React, { useCallback, useState } from "react";
import { RefreshCw, Trash, XCircle } from "lucide-react";

import { Button } from "@/ui/button";
import { useToast } from "@/ui/use-toast";
import { getApiErrorMessage } from "@/lib/api-error";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import useGuardrailTrainingRunCancelMutation from "@/api/guardrail-models/useGuardrailTrainingRunCancelMutation";
import DeleteGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DeleteGuardrailModelDialog";
import RetrainGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/RetrainGuardrailModelDialog";
import { isModelTraining, isModelUsable } from "@/lib/guardrail-models";
import { GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE } from "@/constants/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

type GuardrailModelActionsProps = {
  model: GuardrailModel;
  isUsed: boolean;
  onDeleteConfirmed: () => void;
};

const GuardrailModelActions: React.FunctionComponent<
  GuardrailModelActionsProps
> = ({ model, isUsed, onDeleteConfirmed }) => {
  const { toast } = useToast();
  const [openRetrain, setOpenRetrain] = useState(false);
  const [openCancel, setOpenCancel] = useState(false);
  const [openDelete, setOpenDelete] = useState(false);
  const { mutate: cancelRun, isPending: isCancelling } =
    useGuardrailTrainingRunCancelMutation();

  const isTraining = isModelTraining(model);
  const isUsable = isModelUsable(model);

  const handleCancelRun = useCallback(() => {
    const run = model.latest_run;
    if (!run) return;

    cancelRun(
      { modelId: model.id, runId: run.id },
      {
        onSuccess: () =>
          toast({
            title: "Training cancelled",
            description: isUsable
              ? `"${model.name}" keeps serving its last completed run.`
              : `"${model.name}" has no completed run to serve with.`,
          }),
        onError: (error) =>
          toast({
            title: "Training could not be cancelled",
            description: getApiErrorMessage(error, "Failed to cancel the run"),
            variant: "destructive",
          }),
      },
    );
  }, [cancelRun, model, isUsable, toast]);

  return (
    <div className="flex items-center justify-end gap-2 border-t py-4 pl-9 pr-4">
      {isTraining ? (
        <Button
          variant="outline"
          onClick={() => setOpenCancel(true)}
          disabled={isCancelling}
        >
          <XCircle className="mr-2 size-4" />
          Cancel training
        </Button>
      ) : (
        <Button variant="outline" onClick={() => setOpenRetrain(true)}>
          <RefreshCw className="mr-2 size-4" />
          Retrain
        </Button>
      )}
      <TooltipWrapper
        content={isUsed ? GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE : null}
      >
        <span>
          <Button
            variant="destructive"
            disabled={isUsed}
            onClick={() => setOpenDelete(true)}
          >
            <Trash className="mr-2 size-4" />
            Delete
          </Button>
        </span>
      </TooltipWrapper>

      <RetrainGuardrailModelDialog
        model={model}
        open={openRetrain}
        setOpen={setOpenRetrain}
      />
      <ConfirmDialog
        open={openCancel}
        setOpen={setOpenCancel}
        onConfirm={handleCancelRun}
        title="Cancel training"
        description={
          isUsable
            ? `The run in flight ends cancelled, and "${model.name}" keeps serving its last completed run.`
            : `The run in flight ends cancelled, and "${model.name}" cannot be used in a rule until a new run completes.`
        }
        confirmText="Cancel training"
        cancelText="Keep training"
        confirmButtonVariant="destructive"
      />
      <DeleteGuardrailModelDialog
        model={model}
        open={openDelete}
        setOpen={setOpenDelete}
        onConfirmed={onDeleteConfirmed}
      />
    </div>
  );
};

export default GuardrailModelActions;
