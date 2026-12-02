import React from "react";
import { CellContext } from "@tanstack/react-table";

import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import { PROVIDERS } from "@/constants/providers";
import { ProviderObject, PROVIDER_TYPE } from "@/types/providers";
import { getProviderDisplayName } from "@/lib/provider";
import OpenRouterProviderLabel from "@/v2/pages-shared/llm/OpenRouterProviderLabel";

const AIProviderCell = (
  context: CellContext<ProviderObject, PROVIDER_TYPE>,
) => {
  const row = context.row.original;
  const Icon = PROVIDERS[row.provider]?.icon || null;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="flex gap-1"
    >
      {Icon && <Icon className="text-foreground" />}
      <span data-testid="ai-provider-row-cell" data-provider={row.provider}>
        {row.provider === PROVIDER_TYPE.OPEN_ROUTER ? (
          <OpenRouterProviderLabel />
        ) : (
          getProviderDisplayName(row)
        )}
      </span>
    </CellWrapper>
  );
};

export default AIProviderCell;
