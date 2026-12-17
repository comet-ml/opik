import React, { useMemo, useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import {
  ModelCostGroup,
  SpanCostGroups,
  billedListVersionOf,
  costsMatch,
  groupSpanCosts,
  hasUnitRates,
  parseCostVersion,
  priceBilledGroup,
  sharedCostVersionOf,
  usageForPrices,
  usageRequestOf,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { cn, formatCount } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { formatShare, formatTokens } from "./format";
import { Span } from "@/types/traces";
import useBilledPriceResolve from "@/api/model-prices/useBilledPriceResolve";
import useModelPriceResolveBatch from "@/api/model-prices/useModelPriceResolveBatch";
import CostCard, { CostLinesSkeleton, CostNote, CostSection } from "./CostCard";
import PriceDetails from "./PriceDetails";

const ROW_GRID =
  "grid grid-cols-[minmax(0,1fr)_3rem_4.5rem_6rem] items-start gap-x-3";

const NO_GROUPS: SpanCostGroups = {
  groups: [],
  sentByApp: { spans: 0, cost: 0 },
  total: 0,
};

type ModelGroupDetailsProps = {
  group: ModelCostGroup;
};

const ModelGroupDetails: React.FC<ModelGroupDetailsProps> = ({ group }) => {
  const usage = useMemo(() => usageForPrices(group.spans), [group]);
  const costVersion = sharedCostVersionOf(group.spans);
  const {
    data: today,
    billed,
    isPending,
    isRevalidating,
    isError,
  } = useBilledPriceResolve(
    {
      model: group.model,
      provider: group.provider || undefined,
      usage,
    },
    costVersion,
    { enabled: Boolean(group.model) },
  );
  // A custom rate charges each span for its own usage, and a token slice's rate takes each span's own slice out of its
  // tokens, so the spans are priced one by one only when the row has one.
  const needsSpanPrices = [today, billed].some(
    (resolution) => resolution && hasUnitRates(resolution),
  );
  const spanRequests = useMemo(
    () =>
      group.spans.map((span) => ({
        model: group.model,
        provider: group.provider || undefined,
        usage: usageRequestOf(span.usage),
      })),
    [group],
  );
  const billedSpanRequests = useMemo(() => {
    const listVersion = billedListVersionOf(parseCostVersion(costVersion));
    return spanRequests.map((request) => ({
      ...request,
      list_version: listVersion,
    }));
  }, [spanRequests, costVersion]);
  const todaySpanPrices = useModelPriceResolveBatch(spanRequests, {
    enabled: needsSpanPrices,
  });
  const billedSpanPrices = useModelPriceResolveBatch(billedSpanRequests, {
    enabled: needsSpanPrices && Boolean(billed),
  });
  // Without today's span prices the custom rates would drop out of today's cost and read as a price change, so the
  // group can't be explained. Without the billed ones it is explained with today's, as when the billed prices fail
  // to load.
  const todaySpanPricesFailed = needsSpanPrices && todaySpanPrices.isError;
  const usesBilledSpanPrices =
    needsSpanPrices && Boolean(billed) && !billedSpanPrices.isError;
  const isLoading =
    isPending ||
    (needsSpanPrices && todaySpanPrices.isPending) ||
    (usesBilledSpanPrices && billedSpanPrices.isPending);
  const billedPrices =
    needsSpanPrices && !usesBilledSpanPrices ? undefined : billed;
  const todaySpanResolutions = needsSpanPrices
    ? todaySpanPrices.data
    : undefined;
  const billedSpanResolutions = usesBilledSpanPrices
    ? billedSpanPrices.data
    : undefined;
  const prices = useMemo(
    () =>
      today && !isLoading
        ? priceBilledGroup(group, today, billedPrices, {
            today: todaySpanResolutions,
            billed: billedSpanResolutions,
          })
        : undefined,
    [
      group,
      today,
      billedPrices,
      isLoading,
      todaySpanResolutions,
      billedSpanResolutions,
    ],
  );
  const resolution = prices?.resolution;
  const breakdown = prices?.breakdown;

  if (!group.model) {
    return (
      <CostNote>
        {`${
          group.spans.length === 1 ? "This span has" : "These spans have"
        } no model, so there are no prices to show.`}
      </CostNote>
    );
  }
  if (isError || todaySpanPricesFailed) {
    return <CostNote>Couldn&apos;t load the prices for this model.</CostNote>;
  }
  if (isLoading || isRevalidating || !resolution || !breakdown) {
    return <CostLinesSkeleton />;
  }

  return (
    <PriceDetails
      resolution={resolution}
      lines={breakdown.lines}
      units={breakdown.units}
      today={breakdown.today}
      spans={{
        total: group.spans.length,
        changed: breakdown.changedSpans,
        unrecorded: breakdown.unrecordedSpans,
      }}
      fromVersions={breakdown.fromVersions}
      showsPricesUsed={
        prices?.check === "billed" ||
        (!breakdown.changedSpans && !breakdown.unrecordedSpans)
      }
      mismatch={breakdown.unexplainedSpans > 0 ? breakdown.hints : undefined}
      todayResolution={today}
      builtInChanged={prices?.check === "built_in_changed"}
    />
  );
};

type ModelGroupRowProps = {
  group: ModelCostGroup;
  share?: string;
};

const ModelGroupRow: React.FC<ModelGroupRowProps> = ({ group, share }) => {
  const [isExpanded, setIsExpanded] = useState(false);
  const ExpandIcon = isExpanded ? ChevronDown : ChevronRight;
  const name = group.model || "Unknown model";

  return (
    <div className="flex flex-col gap-2">
      <button
        type="button"
        className={cn(
          ROW_GRID,
          "comet-body-xs rounded-sm text-left hover:bg-muted",
        )}
        onClick={() => setIsExpanded((expanded) => !expanded)}
        aria-expanded={isExpanded}
      >
        <span className="flex min-w-0 items-start gap-1">
          <ExpandIcon className="mt-0.5 size-3 shrink-0 text-muted-slate" />
          <TooltipWrapper
            content={[name, group.provider].filter(Boolean).join(" · ")}
          >
            <span className="flex min-w-0 flex-col">
              <span className="truncate">{name}</span>
              {group.provider && (
                <span className="comet-body-xs truncate text-muted-slate">
                  {group.provider}
                </span>
              )}
            </span>
          </TooltipWrapper>
        </span>
        <span className="text-right tabular-nums">{group.spans.length}</span>
        <span className="text-right tabular-nums">
          {formatTokens(group.inputTokens + group.outputTokens)}
        </span>
        <CostWithShare cost={group.cost} share={share} />
      </button>
      {isExpanded && (
        <div className="ml-[18px] border-l pl-3">
          <ModelGroupDetails group={group} />
        </div>
      )}
    </div>
  );
};

type CostWithShareProps = {
  cost: number;
  share?: string;
};

const CostWithShare: React.FC<CostWithShareProps> = ({ cost, share }) => (
  <span className="flex flex-col items-end tabular-nums">
    <span>{formatExactCost(cost)}</span>
    {share && <span className="comet-body-xs text-muted-slate">{share}</span>}
  </span>
);

type ModelCostBreakdownProps = {
  spans: Span[];
  total: number;
  entity: "trace" | "thread";
  isPending: boolean;
  isError: boolean;
  scopeNote?: string;
};

const ModelCostBreakdown: React.FC<ModelCostBreakdownProps> = ({
  spans,
  total,
  entity,
  isPending,
  isError,
  scopeNote,
}) => {
  // A thread's spans arrive one trace at a time, and the card shows a skeleton until all of them are in, so
  // grouping before that would read every span's usage again for each trace that resolves.
  const {
    groups,
    sentByApp,
    total: spansTotal,
  } = useMemo(
    () => (isPending || isError ? NO_GROUPS : groupSpanCosts(spans)),
    [spans, isPending, isError],
  );
  const spanCount =
    groups.reduce((count, group) => count + group.spans.length, 0) +
    sentByApp.spans;

  const rowCount = groups.length + (sentByApp.spans > 0 ? 1 : 0);
  const shareOf = (cost: number) =>
    rowCount > 1 ? formatShare(cost / spansTotal) : undefined;
  const summary = [
    `${formatCount(spanCount, "span", formatTokens)} with a cost`,
    groups.length > 0 && formatCount(groups.length, "model"),
  ]
    .filter(Boolean)
    .join(" · ");

  const renderTotalNote = () => {
    if (scopeNote) return <CostNote>{scopeNote}</CostNote>;
    if (costsMatch(spansTotal, total)) return null;
    return (
      <CostNote>
        {`The spans found add up to ${formatExactCost(
          spansTotal,
        )}, not the ${entity}'s ${formatExactCost(total)}.`}
      </CostNote>
    );
  };

  const renderBody = () => {
    if (isError) {
      return (
        <CostSection>
          <CostNote>Couldn&apos;t load the spans of this {entity}.</CostNote>
        </CostSection>
      );
    }
    if (isPending) {
      return (
        <CostSection>
          <CostLinesSkeleton />
        </CostSection>
      );
    }
    if (!spanCount) {
      return (
        <CostSection>
          <CostNote>No spans with a cost were found.</CostNote>
        </CostSection>
      );
    }
    if (!groups.length) {
      return (
        <CostSection>
          <span className="comet-body-xs text-muted-slate">{summary}</span>
          <CostNote>
            {sentByApp.spans === 1
              ? "Cost sent by your app; Opik didn't estimate it."
              : "Costs sent by your app; Opik didn't estimate them."}
          </CostNote>
          {renderTotalNote()}
        </CostSection>
      );
    }
    const totalNote = renderTotalNote();
    return (
      <>
        <CostSection>
          <span className="comet-body-xs text-muted-slate">{summary}</span>
          <div
            className={cn(ROW_GRID, "comet-body-xs text-muted-slate")}
            aria-hidden
          >
            <span>Model</span>
            <span className="text-right">Spans</span>
            <span className="text-right">Tokens</span>
            <span className="text-right">Cost</span>
          </div>
          {groups.map((group) => (
            <ModelGroupRow
              key={group.key}
              group={group}
              share={shareOf(group.cost)}
            />
          ))}
          {sentByApp.spans > 0 && (
            <div className={cn(ROW_GRID, "comet-body-xs")}>
              <span className="truncate pl-[18px]">Sent by your app</span>
              <span className="text-right tabular-nums">{sentByApp.spans}</span>
              <span className="text-right text-muted-slate">—</span>
              <CostWithShare
                cost={sentByApp.cost}
                share={shareOf(sentByApp.cost)}
              />
            </div>
          )}
          {sentByApp.spans > 0 && (
            <span className="comet-body-xs text-muted-slate">
              Your app sent these costs; Opik didn&apos;t estimate them.
            </span>
          )}
        </CostSection>
        {totalNote && <CostSection>{totalNote}</CostSection>}
      </>
    );
  };

  return <CostCard total={total}>{renderBody()}</CostCard>;
};

export default ModelCostBreakdown;
