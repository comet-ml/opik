import React, { useCallback, useState } from "react";
import { CellContext } from "@tanstack/react-table";
import { MoreHorizontal, Pencil, RefreshCw, Trash } from "lucide-react";

import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import DeleteGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DeleteGuardrailModelDialog";
import RetrainGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/RetrainGuardrailModelDialog";
import { getPoliciesUsingModel, isModelTraining } from "@/lib/guardrail-models";
import {
  GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE,
  GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE,
} from "@/constants/guardrail-models";
import { GuardrailModel, GuardrailPolicy } from "@/types/guardrails";

/** Passed as the actions column's `customMeta`, the channel the other cells use for extras. */
export type GuardrailModelRowActionsMeta = {
  /** The workspace's policies, so a delete a rule would refuse is disabled before the click. */
  policies: GuardrailPolicy[];
  onOpen: (model: GuardrailModel) => void;
};

/**
 * Open, retrain and delete. Cancel lives in the panel beside the run it ends. A retrain while a run
 * is in flight and a delete while a rule names the model are refused by the backend, so both are
 * disabled here with the reason, since a disabled item explains nothing by itself.
 */
const GuardrailModelRowActionsCell: React.FunctionComponent<
  CellContext<GuardrailModel, unknown>
> = (context) => {
  const model = context.row.original;
  const { policies, onOpen } = (context.column.columnDef.meta?.custom ??
    {}) as GuardrailModelRowActionsMeta;

  const [open, setOpen] = useState(false);
  const [openRetrain, setOpenRetrain] = useState(false);
  const [openDelete, setOpenDelete] = useState(false);

  const isTraining = isModelTraining(model);
  const isUsed = getPoliciesUsingModel(policies ?? [], model.id).length > 0;

  const handleOpen = useCallback(() => {
    setOpen(false);
    onOpen?.(model);
  }, [model, onOpen]);

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="justify-end p-0"
      stopClickPropagation
    >
      <DropdownMenu open={open} onOpenChange={setOpen}>
        <DropdownMenuTrigger asChild>
          <Button variant="minimal" size="icon" className="-mr-2.5">
            <span className="sr-only">Actions menu</span>
            <MoreHorizontal className="size-4" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-52">
          <DropdownMenuItem onClick={handleOpen}>
            <Pencil className="mr-2 size-4" />
            Open
          </DropdownMenuItem>
          <TooltipWrapper
            content={isTraining ? GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE : null}
          >
            <span>
              <DropdownMenuItem
                onClick={() => {
                  setOpenRetrain(true);
                  setOpen(false);
                }}
                disabled={isTraining}
              >
                <RefreshCw className="mr-2 size-4" />
                Retrain
              </DropdownMenuItem>
            </span>
          </TooltipWrapper>
          <DropdownMenuSeparator />
          <TooltipWrapper
            content={isUsed ? GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE : null}
          >
            <span>
              <DropdownMenuItem
                onClick={() => {
                  setOpenDelete(true);
                  setOpen(false);
                }}
                disabled={isUsed}
                variant="destructive"
              >
                <Trash className="mr-2 size-4" />
                Delete
              </DropdownMenuItem>
            </span>
          </TooltipWrapper>
        </DropdownMenuContent>
      </DropdownMenu>
      <RetrainGuardrailModelDialog
        model={model}
        open={openRetrain}
        setOpen={setOpenRetrain}
      />
      <DeleteGuardrailModelDialog
        model={model}
        open={openDelete}
        setOpen={setOpenDelete}
      />
    </CellWrapper>
  );
};

export default GuardrailModelRowActionsCell;
