import React from "react";
import upperFirst from "lodash/upperFirst";
import {
  CostLine,
  ModelPriceResolution,
  UnitCostLine,
  UsageHint,
  describeMismatch,
  describeVersionChange,
  needsBuiltInPrices,
  priceTypeOf,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import useBuiltInPrices from "@/api/model-prices/useBuiltInPrices";
import { CostNote, CostSection } from "./CostCard";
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

// Said only when the prices shown aren't simply today's prices the spans ran at.
const statusOf = (spans: PricedSpanCounts, showsPricesUsed: boolean) => {
  const subject = upperFirst(spansText(spans));
  if (showsPricesUsed) {
    return spans.changed ? `${subject} ran at these prices.` : undefined;
  }
  if (spans.changed) {
    return `These are today's prices. ${subject} ran at different ones.`;
  }
  if (spans.unrecorded) {
    return `These are today's prices. Opik didn't record the ones ${spansText(spans)} ran at.`;
  }
  return undefined;
};

type PriceDetailsProps = {
  resolution: ModelPriceResolution;
  lines: CostLine[];
  units: UnitCostLine[];
  today: number;
  spans: PricedSpanCounts;
  fromVersions: number[];
  showsPricesUsed: boolean;
  mismatch?: UsageHint[];
  notice?: React.ReactNode;
  title?: React.ReactNode;
  // Today's prices, when the lines show the billed ones.
  todayResolution?: ModelPriceResolution;
  builtInChanged?: boolean;
};

const PriceDetails: React.FC<PriceDetailsProps> = ({
  resolution,
  lines,
  units,
  today,
  spans,
  fromVersions,
  showsPricesUsed,
  mismatch,
  notice,
  title,
  todayResolution = resolution,
  builtInChanged = false,
}) => {
  const { data: builtIns } = useBuiltInPrices({
    enabled: needsBuiltInPrices(resolution),
  });
  const versionChange = describeVersionChange(fromVersions, todayResolution);
  const hasPrice = resolution.cost_source !== "none";
  const todayCost = formatExactCost(today);
  const todayNote = showsPricesUsed
    ? `${upperFirst(spansText(spans))} would cost ${todayCost} at today's prices.`
    : `The rates below are today's: ${spansText(spans)} would cost ${todayCost} now.`;

  const status = statusOf(spans, showsPricesUsed);
  const tag = priceTypeOf(resolution, builtIns);
  const notes = (
    <>
      {notice}
      {spans.changed > 0 && (
        <CostNote variant="warning">
          {`${builtInChanged ? "Built-in prices" : "Prices"} changed since ${spansText(spans, spans.changed)} ran${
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
    </>
  );
  const lineItems = (
    <>
      <CostLinesTable resolution={resolution} breakdown={{ lines, units }} />
      {hasPrice && mismatch && (
        <CostNote>{describeMismatch(mismatch)}</CostNote>
      )}
    </>
  );

  if (title) {
    return (
      <>
        <CostSection>
          <div className="flex items-center justify-between gap-3">
            {title}
            <PriceTypeBadge tag={tag} />
          </div>
          {status && (
            <span className="comet-body-xs text-muted-slate">{status}</span>
          )}
          {notes}
        </CostSection>
        <CostSection>{lineItems}</CostSection>
      </>
    );
  }

  return (
    <div className="flex flex-col gap-2">
      <div className="comet-body-xs flex flex-wrap items-center gap-x-2 gap-y-1">
        <PriceTypeBadge tag={tag} />
        {status && <span className="text-muted-slate">{status}</span>}
      </div>
      {notes}
      {lineItems}
    </div>
  );
};

export default PriceDetails;
