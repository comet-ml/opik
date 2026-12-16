import React from "react";
import {
  COST_LINE_LABELS,
  CostLine,
  ModelPriceResolution,
  UnitCostLine,
  describeAmount,
  describeRatePer,
  visibleLines,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { CostNote } from "./CostCard";
import { formatExactPrice, formatPrice, formatTokens } from "./format";

const LINES_GRID =
  "comet-body-xs grid grid-cols-[minmax(0,1fr)_auto_auto_auto] gap-x-4 gap-y-2 whitespace-nowrap tabular-nums";

const rateOf = (line: CostLine) => formatPrice(line.ratePerMillion) ?? "$0";

const unitRateOf = (unit: UnitCostLine) =>
  `${formatExactPrice(unit.rate)} / ${describeRatePer(unit.ratePer, unit.unit)}`;

type CostLinesTableProps = {
  resolution: ModelPriceResolution;
  breakdown: { lines: CostLine[]; units: UnitCostLine[] };
};

const CostLinesTable: React.FC<CostLinesTableProps> = ({
  resolution,
  breakdown,
}) => {
  const { units } = breakdown;
  if (
    resolution.cost_source === "none" ||
    (!resolution.lines.length && !units.length)
  ) {
    return <CostNote>No price applies to this model today.</CostNote>;
  }

  const lines = visibleLines(breakdown.lines, units);

  return (
    <div className="flex flex-col gap-2">
      {lines.length > 0 && (
        <div className={LINES_GRID}>
          <span className="truncate text-muted-slate">Field</span>
          <span className="text-right text-muted-slate">Tokens</span>
          <span className="text-right text-muted-slate">Rate/1M tok</span>
          <span className="text-right text-muted-slate">Cost</span>
          {lines.map((line) => (
            <React.Fragment key={line.name}>
              <span className="truncate">{COST_LINE_LABELS[line.name]}</span>
              <span className="text-right">{formatTokens(line.tokens)}</span>
              <span className="text-right">
                {rateOf(line)}
                {line.usesInputRate && (
                  <sup className="text-muted-slate">*</sup>
                )}
              </span>
              <span className="text-right">{formatExactCost(line.cost)}</span>
            </React.Fragment>
          ))}
        </div>
      )}
      {units.length > 0 && (
        <div
          className={cn(LINES_GRID, lines.length > 0 && "mt-1 border-t pt-3")}
        >
          <span className="truncate text-muted-slate">Custom rates</span>
          <span className="text-right text-muted-slate">Amount</span>
          <span className="text-right text-muted-slate">Rate</span>
          <span className="text-right text-muted-slate">Cost</span>
          {units.map((unit) => (
            <React.Fragment key={unit.fieldKey}>
              <TooltipWrapper content={unit.label}>
                <span className="truncate">{unit.label}</span>
              </TooltipWrapper>
              <span className="text-right">
                {describeAmount(unit.amount, unit.unit)}
              </span>
              <span className="text-right">{unitRateOf(unit)}</span>
              <span className="text-right">{formatExactCost(unit.cost)}</span>
            </React.Fragment>
          ))}
        </div>
      )}
      {lines.some((line) => line.usesInputRate) && (
        <span className="comet-body-xs text-muted-slate">
          * No cache price, so these tokens bill at the input rate.
        </span>
      )}
    </div>
  );
};

export default CostLinesTable;
