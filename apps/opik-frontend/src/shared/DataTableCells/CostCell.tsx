import React from "react";
import { CellContext } from "@tanstack/react-table";
import get from "lodash/get";
import isNumber from "lodash/isNumber";

import { formatCost, FormatCostOptions } from "@/lib/money";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import CostBreakdownHoverCard from "@/shared/CostBreakdown/CostBreakdownHoverCard";
import { CostBreakdownTarget } from "@/shared/CostBreakdown/types";
import { ExperimentItem, ExperimentsCompare } from "@/types/datasets";
import { isAggregatedItem, getTrialAvgTooltip } from "@/lib/trials";
import VerticallySplitCellWrapper, {
  SplitCellRenderContent,
} from "@/shared/DataTableCells/VerticallySplitCellWrapper";

type CostCustomMeta<TData> = {
  costBreakdownTarget?: (row: TData) => CostBreakdownTarget;
};

const CostCell = <TData,>(context: CellContext<TData, string>) => {
  const value = context.getValue();
  const { costBreakdownTarget } = (context.column.columnDef.meta?.custom ??
    {}) as CostCustomMeta<TData>;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      <CostBreakdownHoverCard
        target={costBreakdownTarget?.(context.row.original)}
        tooltip={formatCost(value, { modifier: "full" })}
      >
        <span>{formatCost(value)}</span>
      </CostBreakdownHoverCard>
    </CellWrapper>
  );
};

type CompareCustomMeta = {
  accessor: string;
  formatter?: (value: number, config?: FormatCostOptions) => string;
};

const CompareCostCell: React.FC<CellContext<ExperimentsCompare, unknown>> = (
  context,
) => {
  const experimentCompare = context.row.original;
  const { custom } = context.column.columnDef.meta ?? {};
  const { accessor, formatter = formatCost } = (custom ??
    {}) as CompareCustomMeta;

  const renderContent: SplitCellRenderContent = (item?: ExperimentItem) => {
    const value = get(item, accessor);
    if (!isNumber(value)) return formatCost(undefined);

    const exactValue =
      formatter === formatCost
        ? formatCost(value, { modifier: "full" })
        : formatter(value);
    const tooltipContent = isAggregatedItem(item)
      ? `${exactValue} | ${getTrialAvgTooltip(item.trialCount)}`
      : exactValue;

    return (
      <TooltipWrapper content={tooltipContent}>
        <span>{formatter(value)}</span>
      </TooltipWrapper>
    );
  };

  return (
    <VerticallySplitCellWrapper
      renderContent={renderContent}
      experimentCompare={experimentCompare}
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      rowId={context.row.id}
    />
  );
};

CostCell.Compare = CompareCostCell;

type CustomMeta = {
  aggregationKey?: string;
  dataFormatter?: (value: number, config: unknown) => string;
};

const CostAggregationCell = <TData,>(context: CellContext<TData, string>) => {
  const { custom } = context.column.columnDef.meta ?? {};
  const { aggregationKey, dataFormatter = formatCost } = (custom ??
    {}) as CustomMeta;

  const rowId = context.row.id;
  const { aggregationMap } = context.table.options.meta ?? {};

  const data = aggregationMap?.[rowId] ?? {};
  const rawValue = get(data, aggregationKey ?? "", undefined);
  let value = "";

  // A group sends 0 when none of its rows has a price
  if (isNumber(rawValue) && rawValue !== 0) {
    value = dataFormatter(rawValue, {});
  }

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      {isNumber(rawValue) && value ? (
        <TooltipWrapper content={formatCost(rawValue, { modifier: "full" })}>
          <span className="truncate text-light-slate">{value}</span>
        </TooltipWrapper>
      ) : (
        <span className="truncate text-light-slate">{value}</span>
      )}
    </CellWrapper>
  );
};

CostCell.Aggregation = CostAggregationCell;

export default CostCell;
