import React, { useCallback, useState } from "react";
import { CellContext } from "@tanstack/react-table";
import { Eye, MoreHorizontal, RefreshCw, Trash } from "lucide-react";

import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import DeleteGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DeleteGuardrailModelDialog";
import RetrainGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/RetrainGuardrailModelDialog";
import { getPoliciesUsingModel, isModelTraining } from "@/lib/guardrail-models";
import { GuardrailModel, GuardrailPolicy } from "@/types/guardrails";

export type GuardrailModelRowActionsMeta = {
  policies: GuardrailPolicy[];
  onOpen: (model: GuardrailModel) => void;
};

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
            <Eye className="mr-2 size-4" />
            Open
          </DropdownMenuItem>
          <DropdownMenuItem
            onClick={() => {
              setOpenRetrain(true);
              setOpen(false);
            }}
            disabled={isTraining}
          >
            <RefreshCw className="mr-2 size-4 self-start" />
            <div className="flex flex-col">
              <span>Retrain</span>
              {isTraining && (
                <span className="comet-body-xs">A run is in progress</span>
              )}
            </div>
          </DropdownMenuItem>
          <DropdownMenuSeparator />
          <DropdownMenuItem
            onClick={() => {
              setOpenDelete(true);
              setOpen(false);
            }}
            disabled={isUsed}
            variant="destructive"
          >
            <Trash className="mr-2 size-4 self-start" />
            <div className="flex flex-col">
              <span>Delete</span>
              {isUsed && (
                <span className="comet-body-xs">Used by a policy rule</span>
              )}
            </div>
          </DropdownMenuItem>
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
