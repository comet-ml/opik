import React from "react";
import { CellContext } from "@tanstack/react-table";

import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import { PROVIDERS } from "@/constants/providers";
import { ProviderObject, PROVIDER_TYPE } from "@/types/providers";
import { getProviderDisplayName } from "@/lib/provider";
import useAppStore from "@/store/AppStore";
import useOpenRouterRegion from "@/api/provider-keys/useOpenRouterRegion";

const AIProviderCell = (
  context: CellContext<ProviderObject, PROVIDER_TYPE>,
) => {
  const row = context.row.original;
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data: openRouterRegionInfo } = useOpenRouterRegion({
    workspaceName,
  });
  const Icon = PROVIDERS[row.provider]?.icon || null;
  const providerKeyLabel = getProviderDisplayName(
    row,
    openRouterRegionInfo?.region,
  );

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="flex gap-1"
    >
      {Icon && <Icon className="text-foreground" />}
      <span data-testid="ai-provider-row-cell" data-provider={row.provider}>
        {providerKeyLabel}
      </span>
    </CellWrapper>
  );
};

export default AIProviderCell;
