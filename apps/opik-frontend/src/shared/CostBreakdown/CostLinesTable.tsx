import React, { useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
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
import { CostNote } from "./CostCard";
import { formatExactPrice, formatPrice, formatTokens } from "./format";

const rateOf = (line: CostLine) => formatPrice(line.ratePerMillion) ?? "$0";

const unitRateOf = (unit: UnitCostLine) =>
  `${formatExactPrice(unit.rate)} / ${describeRatePer(unit.ratePer, unit.unit)}`;

const unitFormulaOf = (unit: UnitCostLine) => {
  const product = `${formatTokens(unit.billed)} × ${formatExactPrice(unit.rate)}`;
  const quoted =
    unit.ratePer === 1 ? product : `${product} ÷ ${formatTokens(unit.ratePer)}`;
  return `${quoted} = ${formatExactCost(unit.cost)}`;
};

type CostLinesTableProps = {
  resolution: ModelPriceResolution;
  breakdown: { lines: CostLine[]; units: UnitCostLine[] };
};

const CostLinesTable: React.FC<CostLinesTableProps> = ({
  resolution,
  breakdown,
}) => {
  const [isDetailsOpen, setIsDetailsOpen] = useState(false);
  const { units } = breakdown;
  if (
    resolution.cost_source === "none" ||
    (!resolution.lines.length && !units.length)
  ) {
    return <CostNote>No price applies to this model today.</CostNote>;
  }

  const lines = visibleLines(breakdown.lines, units);
  const DetailsIcon = isDetailsOpen ? ChevronDown : ChevronRight;
  const hasCarved = lines.some((line) => line.carved);
  const hasCapped = units.some((unit) => unit.capped);

  return (
    <div className="flex flex-col gap-2">
      {lines.length > 0 && (
        <div className="comet-body-xs grid grid-cols-[1fr_auto_auto_auto] gap-x-4 gap-y-1 tabular-nums">
          <span className="text-muted-slate">Field</span>
          <span className="text-right text-muted-slate">Tokens</span>
          <span className="text-right text-muted-slate">Rate / 1M tok</span>
          <span className="text-right text-muted-slate">Cost</span>
          {lines.map((line) => (
            <React.Fragment key={line.name}>
              <span>{COST_LINE_LABELS[line.name]}</span>
              <span className="text-right">
                {formatTokens(line.tokens)}
                {line.carved ? <sup className="text-muted-slate">†</sup> : null}
              </span>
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
        <div className="comet-body-xs grid grid-cols-[1fr_auto_auto_auto] gap-x-4 gap-y-1 tabular-nums">
          <span className="text-muted-slate">Priced on its own</span>
          <span className="text-right text-muted-slate">Amount</span>
          <span className="text-right text-muted-slate">Rate</span>
          <span className="text-right text-muted-slate">Cost</span>
          {units.map((unit) => (
            <React.Fragment key={unit.fieldKey}>
              <span>
                {unit.label}
                {unit.builtIn && (
                  <span className="text-muted-slate"> (built-in rate)</span>
                )}
              </span>
              <span className="text-right">
                {describeAmount(unit.billed, unit.unit)}
                {unit.capped && <sup className="text-muted-slate">‡</sup>}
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
      {hasCarved && (
        <span className="comet-body-xs text-muted-slate">
          † Leaves out the tokens a rate below bills instead.
        </span>
      )}
      {hasCapped && (
        <span className="comet-body-xs text-muted-slate">
          ‡ The span reported more than its tokens hold, so only what it has is
          billed at this rate.
        </span>
      )}
      <button
        type="button"
        className="comet-body-xs flex w-fit items-center gap-1 text-muted-slate hover:text-foreground"
        onClick={() => setIsDetailsOpen((open) => !open)}
        aria-expanded={isDetailsOpen}
      >
        <DetailsIcon className="size-3.5" />
        <span>Calculation details</span>
      </button>
      {isDetailsOpen && (
        <div className="comet-body-xs flex flex-col gap-1 rounded-md bg-muted px-2 py-1.5">
          {lines.length > 0 && (
            <>
              <span className="text-muted-slate">
                Cost = tokens × rate ÷ 1,000,000
              </span>
              <div className="grid grid-cols-[auto_1fr_auto] gap-x-3 gap-y-1 tabular-nums">
                {lines.map((line) => (
                  <React.Fragment key={line.name}>
                    <span>{COST_LINE_LABELS[line.name]}</span>
                    <span className="min-w-0 break-all font-mono text-muted-slate">
                      {line.source || "—"}
                    </span>
                    <span className="text-right">
                      {`${formatTokens(line.tokens)} × ${formatExactPrice(
                        line.ratePerMillion,
                      )} ÷ 1M = ${formatExactCost(line.cost)}`}
                    </span>
                  </React.Fragment>
                ))}
              </div>
            </>
          )}
          {units.length > 0 && (
            <>
              <span className="text-muted-slate">
                Cost = amount × rate, divided by the amount the rate is quoted
                for
              </span>
              <div className="grid grid-cols-[auto_1fr_auto] gap-x-3 gap-y-1 tabular-nums">
                {units.map((unit) => (
                  <React.Fragment key={unit.fieldKey}>
                    <span>{unit.label}</span>
                    <span className="min-w-0 break-all font-mono text-muted-slate">
                      {unit.fieldKey}
                    </span>
                    <span className="text-right">{unitFormulaOf(unit)}</span>
                  </React.Fragment>
                ))}
              </div>
              {units
                .filter((unit) => unit.carved)
                .map((unit) => (
                  <span key={unit.fieldKey} className="text-muted-slate">
                    {`${unit.label} are counted in the ${unit.partOf} tokens, so they're taken out of that line and billed at this rate instead.`}
                  </span>
                ))}
            </>
          )}
        </div>
      )}
    </div>
  );
};

export default CostLinesTable;
