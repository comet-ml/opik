import React from "react";
import upperFirst from "lodash/upperFirst";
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
  title?: React.ReactNode;
  // Today's prices, when the lines show the billed ones.
  todayResolution?: ModelPriceResolution;
  builtInChanged?: boolean;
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

  const status = `${
    showsPricesUsed
      ? `Prices used when ${spansText(spans)} ran`
      : "Today's prices"
  }. ${statusText(spans)}.`;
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
      {hasPrice && resolution.lines.length > 0 ? (
        <CostLinesTable lines={visibleLines(lines)} />
      ) : (
        <CostNote>No price applies to this model today.</CostNote>
      )}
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
            <PriceTypeBadge tag={tag} size="md" />
          </div>
          <span className="comet-body-s text-muted-slate">{status}</span>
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
        <span className="text-muted-slate">{status}</span>
      </div>
      {notes}
      {lineItems}
    </div>
  );
};

export default PriceDetails;
