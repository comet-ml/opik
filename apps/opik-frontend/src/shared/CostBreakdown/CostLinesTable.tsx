import React from "react";
import {
  COST_LINE_LABELS,
  CostLine,
  ModelPriceResolution,
  UnitCostLine,
  describeAmount,
  describeRatePer,
  tokenSliceLineOf,
  visibleLines,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import { CostNote } from "./CostCard";
import { formatExactPrice, formatPrice, formatTokens } from "./format";

const LINES_GRID =
  "comet-body-xs grid grid-cols-[minmax(6rem,1fr)_auto_auto_auto] gap-x-4 gap-y-2 whitespace-nowrap tabular-nums";

// Amounts and rates in a unit like "1,136 milliseconds" can be wider than the card, so they wrap at spaces
// instead of squeezing the label column to nothing.
const RATES_GRID =
  "comet-body-xs grid grid-cols-[minmax(6rem,1fr)_auto_auto_auto] gap-x-4 gap-y-2 tabular-nums";

// The label column takes what the numbers leave, so a long label wraps there instead of being cut.
const LABEL = "whitespace-normal break-words";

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

  const visible = visibleLines(breakdown.lines, units);
  const slices = units.filter((unit) => tokenSliceLineOf(unit));
  const rates = units.filter((unit) => !tokenSliceLineOf(unit));
  // A slice billed at its own rate sits under the input or output line its tokens came out of.
  const tokenRows = breakdown.lines.flatMap((line) => [
    ...(visible.includes(line) ? [line] : []),
    ...slices.filter((slice) => tokenSliceLineOf(slice) === line.name),
  ]);
  const hasTokenRows = tokenRows.length > 0;

  return (
    <div className="flex flex-col gap-2">
      {hasTokenRows && (
        <div className={LINES_GRID}>
          <span className="truncate text-muted-slate">Field</span>
          <span className="text-right text-muted-slate">Tokens</span>
          <span className="text-right text-muted-slate">Rate/1M tok</span>
          <span className="text-right text-muted-slate">Cost</span>
          {tokenRows.map((row) =>
            "name" in row ? (
              <React.Fragment key={row.name}>
                <span className={LABEL}>{COST_LINE_LABELS[row.name]}</span>
                <span className="text-right">{formatTokens(row.tokens)}</span>
                <span className="text-right">
                  {rateOf(row)}
                  {row.usesInputRate && (
                    <sup className="text-muted-slate">*</sup>
                  )}
                </span>
                <span className="text-right">{formatExactCost(row.cost)}</span>
              </React.Fragment>
            ) : (
              <React.Fragment key={row.fieldKey}>
                <span className={LABEL}>{row.label}</span>
                <span className="text-right">{formatTokens(row.amount)}</span>
                <span className="text-right">{formatExactPrice(row.rate)}</span>
                <span className="text-right">{formatExactCost(row.cost)}</span>
              </React.Fragment>
            ),
          )}
        </div>
      )}
      {rates.length > 0 && (
        <div className={cn(RATES_GRID, hasTokenRows && "mt-1 border-t pt-3")}>
          <span className="truncate text-muted-slate">Custom rates</span>
          <span className="text-right text-muted-slate">Amount</span>
          <span className="text-right text-muted-slate">Rate</span>
          <span className="whitespace-nowrap text-right text-muted-slate">
            Cost
          </span>
          {rates.map((unit) => (
            <React.Fragment key={unit.fieldKey}>
              <span className={LABEL}>{unit.label}</span>
              <span className="text-right">
                {describeAmount(unit.amount, unit.unit)}
              </span>
              <span className="text-right">{unitRateOf(unit)}</span>
              <span className="whitespace-nowrap text-right">
                {formatExactCost(unit.cost)}
              </span>
            </React.Fragment>
          ))}
        </div>
      )}
      {visible.some((line) => line.usesInputRate) && (
        <span className="comet-body-xs text-muted-slate">
          * No cache price, so these tokens bill at the input rate.
        </span>
      )}
    </div>
  );
};

export default CostLinesTable;
