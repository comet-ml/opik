import React, { useState } from "react";
import { CellContext } from "@tanstack/react-table";
import { RotateCcw, Trash } from "lucide-react";
import { Button } from "@/ui/button";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import {
  CatalogEntry,
  describeRemoval,
  isSetAsideRow,
} from "@/lib/model-prices";
import { DELETE_MODEL_LABEL, RESTORE_DEFAULTS_LABEL } from "./format";

export type PriceRowActions = {
  onRemove: (entry: CatalogEntry) => void;
  customRatesEnabled: boolean;
};

const PriceRowActionsCell: React.FC<CellContext<CatalogEntry, unknown>> = (
  context,
) => {
  const [isConfirmOpen, setIsConfirmOpen] = useState(false);
  const entry = context.row.original;
  const { custom } = context.column.columnDef.meta ?? {};
  const { onRemove, customRatesEnabled } = (custom ?? {}) as PriceRowActions;
  const isSetAside = isSetAsideRow(entry.row, customRatesEnabled);
  const isOverride = entry.type === "override";
  const actionLabel = isOverride ? RESTORE_DEFAULTS_LABEL : "Delete";
  const Icon = isOverride ? RotateCcw : Trash;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="justify-center px-0"
      stopClickPropagation
    >
      {entry.row && entry.type !== "default" && (
        <>
          <ConfirmDialog
            open={isConfirmOpen}
            setOpen={setIsConfirmOpen}
            onConfirm={() => onRemove(entry)}
            title={
              isOverride
                ? `Restore the defaults of ${entry.model}?`
                : `Delete ${entry.model}`
            }
            description={describeRemoval(
              isOverride || Boolean(entry.shadowsBuiltIn),
              Boolean(entry.row.custom_rates?.length),
            )}
            confirmText={
              isOverride ? RESTORE_DEFAULTS_LABEL : DELETE_MODEL_LABEL
            }
            confirmButtonVariant="destructive"
          />
          <TooltipWrapper
            content={
              isSetAside
                ? "Custom rates price this model, and they're off for your organization"
                : actionLabel
            }
          >
            {/* A disabled button gets no pointer events, so the span keeps its tooltip. */}
            <span>
              <Button
                variant="minimal"
                size="icon-2xs"
                aria-label={`${actionLabel}: ${entry.model}`}
                disabled={isSetAside}
                onClick={() => setIsConfirmOpen(true)}
              >
                <Icon />
              </Button>
            </span>
          </TooltipWrapper>
        </>
      )}
    </CellWrapper>
  );
};

export default PriceRowActionsCell;
