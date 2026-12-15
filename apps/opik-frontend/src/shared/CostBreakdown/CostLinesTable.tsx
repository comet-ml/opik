import React from "react";
import { COST_LINE_LABELS, CostLine } from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { formatPrice, formatTokens } from "./format";

const rateOf = (line: CostLine) => formatPrice(line.ratePerMillion) ?? "$0";

type CostLinesTableProps = {
  lines: CostLine[];
};

const CostLinesTable: React.FC<CostLinesTableProps> = ({ lines }) => (
  <div className="flex flex-col gap-2">
    <div className="comet-body-s grid grid-cols-[1fr_auto_auto_auto] gap-x-4 gap-y-2 tabular-nums">
      <span className="text-muted-slate">Field</span>
      <span className="text-right text-muted-slate">Tokens</span>
      <span className="text-right text-muted-slate">Rate/1M tok</span>
      <span className="text-right text-muted-slate">Cost</span>
      {lines.map((line) => (
        <React.Fragment key={line.name}>
          <span>{COST_LINE_LABELS[line.name]}</span>
          <span className="text-right">{formatTokens(line.tokens)}</span>
          <span className="text-right">
            {rateOf(line)}
            {line.usesInputRate && <sup className="text-muted-slate">*</sup>}
          </span>
          <span className="text-right">{formatExactCost(line.cost)}</span>
        </React.Fragment>
      ))}
    </div>
    {lines.some((line) => line.usesInputRate) && (
      <span className="comet-body-xs text-muted-slate">
        * No cache price, so these tokens bill at the input rate.
      </span>
    )}
  </div>
);

export default CostLinesTable;
