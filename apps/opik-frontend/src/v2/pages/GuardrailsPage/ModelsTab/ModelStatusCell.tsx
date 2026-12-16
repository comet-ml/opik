import React from "react";
import { CellContext } from "@tanstack/react-table";

import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import ModelReadyTag from "@/v2/pages-shared/guardrails/GuardrailModel/ModelReadyTag";
import { hasLatestRunToShow } from "@/lib/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

const ModelStatusCell = (context: CellContext<GuardrailModel, unknown>) => {
  const model = context.row.original;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="gap-2"
    >
      <ModelReadyTag model={model} />
      {hasLatestRunToShow(model) && (
        <TrainingRunStatusPill run={model.latest_run!} />
      )}
    </CellWrapper>
  );
};

export default ModelStatusCell;
