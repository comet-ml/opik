import React from "react";
import {
  CostLine,
  ModelPriceResolution,
  UsageHint,
  describeMismatch,
  describeVersionChange,
  needsBuiltInPrices,
  priceTypeOf,
  visibleLines,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import useBuiltInPrices from "@/api/model-prices/useBuiltInPrices";
import { CostNote } from "./CostCard";
import CostLinesTable from "./CostLinesTable";
import PriceTypeBadge from "./PriceTypeBadge";

export type PricedSpanCounts = {
  total: number;
  changed: number;
  unrecorded: number;
};

const spansText = (spans: PricedSpanCounts, count = spans.total) => {
  if (count !== spans.total) return `${count} of these ${spans.total} spans`;
  return spans.total === 1 ? "this span" : "these spans";
};

const statusText = (spans: PricedSpanCounts) => {
  const pronoun = spans.total === 1 ? "it" : "they";
  if (spans.changed) return `Changed since ${pronoun} ran`;
  if (spans.unrecorded) return `Not recorded when ${pronoun} ran`;
  return "Still current";
};

type PriceDetailsProps = {
  resolution: ModelPriceResolution;
  lines: CostLine[];
  today: number;
  spans: PricedSpanCounts;
  fromVersions: number[];
  showsPricesUsed: boolean;
  mismatch?: UsageHint[];
  notice?: React.ReactNode;
  className?: string;
};

const PriceDetails: React.FC<PriceDetailsProps> = ({
  resolution,
  lines,
  today,
  spans,
  fromVersions,
  showsPricesUsed,
  mismatch,
  notice,
  className,
}) => {
  const { data: builtIns } = useBuiltInPrices({
    enabled: needsBuiltInPrices(resolution),
  });
  const versionChange = describeVersionChange(fromVersions, resolution);
  const hasPrice = resolution.cost_source !== "none";
  const todayNote = `The rates below are today's: ${spansText(
    spans,
  )} would cost ${formatExactCost(today)} now.`;

  return (
    <div className={cn("flex flex-col gap-2", className)}>
      <div className="comet-body-xs flex flex-wrap items-center gap-x-2 gap-y-1">
        <span className="text-muted-slate">
          {showsPricesUsed
            ? `Prices used when ${spansText(spans)} ran`
            : "Today's prices"}
        </span>
        <PriceTypeBadge tag={priceTypeOf(resolution, builtIns)} />
        <span className="text-muted-slate">· {statusText(spans)}</span>
      </div>
      {notice}
      {spans.changed > 0 && (
        <CostNote variant="warning">
          {`Prices changed since ${spansText(spans, spans.changed)} ran${
            versionChange ? ` (${versionChange})` : ""
          }. ${todayNote}`}
        </CostNote>
      )}
      {spans.unrecorded > 0 && !spans.changed && (
        <CostNote variant="warning">
          {`Opik didn't record which prices ${spansText(
            spans,
            spans.unrecorded,
          )} used. ${todayNote}`}
        </CostNote>
      )}
      {hasPrice && resolution.lines.length > 0 ? (
        <CostLinesTable lines={visibleLines(lines)} />
      ) : (
        <CostNote>No price applies to this model today.</CostNote>
      )}
      {hasPrice && mismatch && (
        <CostNote>{describeMismatch(mismatch)}</CostNote>
      )}
    </div>
  );
};

export default PriceDetails;
