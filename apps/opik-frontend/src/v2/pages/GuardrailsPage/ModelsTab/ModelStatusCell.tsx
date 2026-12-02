import React from "react";
import { CellContext } from "@tanstack/react-table";

import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import ModelActiveTag from "@/v2/pages-shared/guardrails/GuardrailModel/ModelActiveTag";
import { GuardrailModel } from "@/types/guardrails";

/**
 * Two facts side by side, because a model has no status of its own: whether a rule can use it, and
 * what its latest run is doing. "Active, training" is a model being retrained while it serves.
 */
const ModelStatusCell = (context: CellContext<GuardrailModel, unknown>) => {
  const model = context.row.original;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="gap-2"
    >
      <ModelActiveTag model={model} />
      {model.latest_run && <TrainingRunStatusPill run={model.latest_run} />}
    </CellWrapper>
  );
};

export default ModelStatusCell;
